package software.medusa.codefarm.backend.sandbox

import io.micronaut.serde.ObjectMapper
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger(Daemon::class.java)

private const val okStatus = 200

private const val noContentStatus = 204

/** Where statuses stop meaning success, at redirects. */
private const val firstUnsuccessfulStatus = 300

/** Longer than the worker holds a request for the next command. */
private val nextTimeout = Duration.ofSeconds(60)

private val requestTimeout = Duration.ofMinutes(5)

/** How long the daemon waits to ask again after the worker couldn't be reached. */
private val retryDelay = Duration.ofSeconds(2)

/** The most of what a command prints that's answered: its end, where failures usually are. */
private const val maxOutputLength = 50_000

/** The longest file read back to the worker. */
private const val maxReadLength = 200_000

/**
 * Runs, in [workspace], the commands the worker at [workerUrl] sends for the sandbox [token] names:
 * it asks for each, runs it, and answers how it went, until it's stopped. Holds no secret but the
 * token, which only lets it talk for its own sandbox.
 */
class Daemon(
    private val workerUrl: URI,
    private val token: String,
    private val workspace: Path,
    private val objectMapper: ObjectMapper = ObjectMapper.getDefault(),
) {
  private val httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

  @Volatile private var stopping = false

  @Volatile private var running: Process? = null

  fun run() {
    logger.info("Asking {} for commands", workerUrl)
    while (!stopping) {
      try {
        next()?.let { command -> answer(command.id, execute(command)) }
      } catch (exception: IOException) {
        if (stopping) return
        logger.warn("Reaching the worker failed: {}", exception.toString())
        Thread.sleep(retryDelay)
      }
    }
  }

  /** Stops asking, and kills the command running, if any. */
  fun stop() {
    stopping = true
    running?.let(::kill)
  }

  private fun next(): Command? {
    val response =
        httpClient.send(
            request(SandboxApi.next, nextTimeout).GET().build(),
            HttpResponse.BodyHandlers.ofByteArray(),
        )
    return when (response.statusCode()) {
      okStatus -> objectMapper.readValue(response.body(), Command::class.java)
      noContentStatus -> null
      else -> throw IOException("The worker answered ${response.statusCode()}")
    }
  }

  private fun answer(commandId: Long, result: CommandResult) {
    val response =
        httpClient.send(
            request(SandboxApi.result(commandId), requestTimeout)
                .header("Content-Type", "application/json")
                .POST(
                    HttpRequest.BodyPublishers.ofByteArray(objectMapper.writeValueAsBytes(result))
                )
                .build(),
            HttpResponse.BodyHandlers.discarding(),
        )
    if (response.statusCode() >= firstUnsuccessfulStatus) {
      logger.warn("The worker refused the result of {}: {}", commandId, response.statusCode())
    }
  }

  private fun execute(command: Command): CommandResult =
      try {
        when (command) {
          is Run -> run(command)
          is ReadFile -> CommandResult(readFile(resolve(command.path)))
          is WriteFile -> {
            val path = resolve(command.path)
            path.parent?.let(Files::createDirectories)
            Files.writeString(path, command.content)
            CommandResult()
          }
          is Receive -> receive(command)
          is Send -> send(command)
        }
      } catch (exception: IOException) {
        CommandResult(error = exception.message ?: exception.javaClass.simpleName)
      }

  private fun run(command: Run): CommandResult {
    val directory = resolve(command.directory)
    if (!Files.isDirectory(directory)) {
      return CommandResult(error = "There's no directory `${command.directory}`")
    }

    val process =
        ProcessBuilder("bash", "-c", command.command)
            .directory(directory.toFile())
            .redirectErrorStream(true)
            .redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null")))
            .start()
    running = process

    val output = TailBuffer(maxOutputLength)
    val reader =
        Thread.ofVirtual().start {
          process.inputStream.reader().use { input ->
            val buffer = CharArray(DEFAULT_BUFFER_SIZE)
            while (true) {
              val read = input.read(buffer)
              if (read < 0) break
              output.append(buffer, read)
            }
          }
        }

    try {
      val ended = process.waitFor(command.timeoutSeconds, TimeUnit.SECONDS)
      if (!ended) kill(process)
      reader.join()
      return CommandResult(output.toString(), exitCode = if (ended) process.exitValue() else null)
    } finally {
      running = null
    }
  }

  private fun readFile(path: Path): String {
    if (Files.size(path) > maxReadLength) {
      throw IOException("The file is longer than $maxReadLength bytes")
    }
    return Files.readString(path)
  }

  private fun receive(command: Receive): CommandResult {
    val path = resolve(command.path)
    path.parent?.let(Files::createDirectories)
    val response =
        httpClient.send(
            request(SandboxApi.blob(command.id), requestTimeout).GET().build(),
            HttpResponse.BodyHandlers.ofFile(path),
        )
    if (response.statusCode() != okStatus) {
      Files.deleteIfExists(path)
      throw IOException("The worker answered ${response.statusCode()}")
    }
    return CommandResult()
  }

  private fun send(command: Send): CommandResult {
    val response =
        httpClient.send(
            request(SandboxApi.blob(command.id), requestTimeout)
                .PUT(HttpRequest.BodyPublishers.ofFile(resolve(command.path)))
                .build(),
            HttpResponse.BodyHandlers.discarding(),
        )
    if (response.statusCode() >= firstUnsuccessfulStatus) {
      throw IOException("The worker answered ${response.statusCode()}")
    }
    return CommandResult()
  }

  private fun resolve(path: String): Path = workspace.resolve(path).normalize()

  private fun request(path: String, timeout: Duration): HttpRequest.Builder =
      HttpRequest.newBuilder(workerUrl.resolve(path))
          .timeout(timeout)
          .header("Authorization", "Bearer $token")
}

/** Kills a process and whatever it started. */
private fun kill(process: Process) {
  process.descendants().forEach { it.destroyForcibly() }
  process.destroyForcibly()
}

/** Keeps the last [capacity] characters appended, telling how many came before them. */
private class TailBuffer(private val capacity: Int) {
  private val text = StringBuilder()

  private var dropped = 0L

  @Synchronized
  fun append(chars: CharArray, length: Int) {
    text.appendRange(chars, 0, length)
    val excess = text.length - capacity
    if (excess > 0) {
      text.deleteRange(0, excess)
      dropped += excess
    }
  }

  @Synchronized
  override fun toString(): String =
      if (dropped == 0L) text.toString() else "[$dropped characters left out]\n$text"
}
