package software.medusa.codefarm.backend.worker

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpHandler
import io.micronaut.serde.ObjectMapper
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import software.medusa.codefarm.backend.sandbox.CommandResult
import software.medusa.codefarm.backend.sandbox.SandboxApi

/** How long a daemon's ask for the next command is held, when there's none, before 204. */
private const val holdSeconds = 25L

private const val okStatus = 200

private const val noContentStatus = 204

private const val badRequestStatus = 400

private const val unauthorizedStatus = 401

private const val notFoundStatus = 404

private const val methodNotAllowedStatus = 405

private val commandPathPattern = Regex("""^${SandboxApi.prefix}/commands/(\d+)/(result|blob)$""")

private const val bearerPrefix = "Bearer "

/**
 * Where the sandboxes' daemons dial in, as [SandboxApi] says: each, by its token, asks for the
 * commands of its own sandbox, and answers them.
 */
class SandboxEndpoint(
    private val sandboxes: Sandboxes,
    private val objectMapper: ObjectMapper = ObjectMapper.getDefault(),
) : HttpHandler {
  override fun handle(exchange: HttpExchange) {
    exchange.use {
      val channel =
          exchange.requestHeaders
              .getFirst("Authorization")
              ?.takeIf { it.startsWith(bearerPrefix) }
              ?.let { sandboxes.channelOf(it.removePrefix(bearerPrefix)) }
      if (channel == null) {
        exchange.sendResponseHeaders(unauthorizedStatus, -1)
        return
      }

      val path = exchange.requestURI.path
      if (path == SandboxApi.next) {
        if (exchange.requestMethod != "GET") return exchange.status(methodNotAllowedStatus)
        return next(exchange, channel)
      }

      val match = commandPathPattern.matchEntire(path) ?: return exchange.status(notFoundStatus)
      val id = match.groupValues[1].toLong()
      when (match.groupValues[2] to exchange.requestMethod) {
        "result" to "POST" -> result(exchange, channel, id)
        "blob" to "GET" -> download(exchange, channel, id)
        "blob" to "PUT" -> upload(exchange, channel, id)
        else -> exchange.status(methodNotAllowedStatus)
      }
    }
  }

  private fun next(exchange: HttpExchange, channel: Channel) {
    channel.seen()
    val command = channel.commands.poll(holdSeconds, TimeUnit.SECONDS)
    channel.seen()
    if (command == null) return exchange.status(noContentStatus)

    val body = objectMapper.writeValueAsBytes(command)
    exchange.responseHeaders.add("Content-Type", "application/json")
    try {
      exchange.sendResponseHeaders(okStatus, body.size.toLong())
      exchange.responseBody.write(body)
    } catch (exception: IOException) {
      // The daemon didn't get it, so it's given again
      channel.commands.put(command)
      throw exception
    }
  }

  private fun result(exchange: HttpExchange, channel: Channel, id: Long) {
    val result =
        try {
          objectMapper.readValue(exchange.requestBody.readAllBytes(), CommandResult::class.java)
        } catch (_: IOException) {
          return exchange.status(badRequestStatus)
        }
    val waiting = channel.results[id] ?: return exchange.status(notFoundStatus)
    waiting.complete(result)
    exchange.status(noContentStatus)
  }

  private fun download(exchange: HttpExchange, channel: Channel, id: Long) {
    val file = channel.blobs[id] ?: return exchange.status(notFoundStatus)
    exchange.responseHeaders.add("Content-Type", "application/octet-stream")
    exchange.sendResponseHeaders(okStatus, Files.size(file))
    Files.newInputStream(file).use { it.transferTo(exchange.responseBody) }
  }

  private fun upload(exchange: HttpExchange, channel: Channel, id: Long) {
    val file = channel.blobs[id] ?: return exchange.status(notFoundStatus)
    Files.copy(exchange.requestBody, file, StandardCopyOption.REPLACE_EXISTING)
    exchange.status(noContentStatus)
  }
}

private fun HttpExchange.status(status: Int) {
  sendResponseHeaders(status, -1)
}
