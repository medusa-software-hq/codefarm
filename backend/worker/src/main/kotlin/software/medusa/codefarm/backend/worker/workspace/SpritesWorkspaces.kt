package software.medusa.codefarm.backend.worker.workspace

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.domain_logic.WorkspaceLink

/** Where Sprites are, and the token to reach them with, asked for again on every call. */
data class SpritesSettings(
    val token: () -> String,
    val baseUrl: String = "https://api.sprites.dev",
)

/**
 * Workspaces as Sprites: persistent Linux VMs that sleep when idle and keep their disk. One sprite
 * per task and generation; the agent's files live in its home's `work` folder.
 */
class SpritesWorkspaces(private val settings: SpritesSettings) : Workspaces {
  private val client = HttpClient.newBuilder().connectTimeout(connectTimeout).build()

  override suspend fun reopen(link: WorkspaceLink): Workspace? {
    if (link.provider != provider) return null
    val response = call("GET", "/v1/sprites/${link.externalRef}", timeout = apiTimeout)
    return when (response.statusCode()) {
      okStatus -> SpriteWorkspace(link.externalRef)
      notFoundStatus -> null
      else -> throw failure("Reading sprite ${link.externalRef}", response)
    }
  }

  override suspend fun create(task: TaskId, generation: Int): Pair<WorkspaceLink, Workspace> {
    val name = "codefarm-${task.value}-g$generation"
    val body = buildJsonObject {
      put("name", JsonPrimitive(name))
      put("wait_for_capacity", JsonPrimitive(true))
    }
    val response =
        call(
            "POST",
            "/v1/sprites",
            body.toString().toByteArray(),
            "application/json",
            createTimeout,
        )
    // A sprite of that name exists if an earlier try created it and then failed
    if (
        response.statusCode() !in okStatuses &&
            call("GET", "/v1/sprites/$name", timeout = apiTimeout).statusCode() != okStatus
    ) {
      throw failure("Creating sprite $name", response)
    }
    val workspace = SpriteWorkspace(name)
    workspace.run("mkdir -p $workFolder", "/", setupTimeout)
    return WorkspaceLink(generation, provider, name) to workspace
  }

  private inner class SpriteWorkspace(private val name: String) : Workspace {
    override suspend fun run(command: String, directory: String, timeout: Duration): CommandResult {
      val id = newUuid().toString()
      val out = "$controlFolder/$id.out"
      // Output goes to a file, so the response carries only the exit frame; only its end is kept
      val wrapper =
          "mkdir -p $controlFolder; " +
              "{ cd \"\$2\" && timeout -k 10 ${timeout.inWholeSeconds} bash -c \"\$1\"; } " +
              ">\"\$3\" 2>&1; c=\$?; tail -c $maxCommandOutput \"\$3\" >\"\$3.tail\"; " +
              "rm -f \"\$3\"; exit \$c"
      val folder = if (directory.startsWith("/")) directory else "$workFolder/$directory"
      val query =
          listOf("bash", "-c", wrapper, "codefarm", command, folder, out).joinToString("&") {
            "cmd=${encode(it)}"
          } + "&path=bash"
      val response = call("POST", "/v1/sprites/$name/exec?$query", timeout = timeout + execSlack)
      if (response.statusCode() != okStatus) throw failure("Running a command", response)
      val code = exitCodeOf(response.body())
      val output = readAbsolute("$out.tail")?.decodeToString().orEmpty()
      call(
          "DELETE",
          "/v1/sprites/$name/fs/delete?path=${encode("$out.tail")}",
          timeout = apiTimeout,
      )
      return CommandResult(code.takeUnless { it == timedOutCode || it == killedCode }, output)
    }

    override suspend fun readFile(path: String): ByteArray? = readAbsolute(absolute(path))

    override suspend fun writeFile(path: String, content: ByteArray) {
      val response =
          call(
              "PUT",
              "/v1/sprites/$name/fs/write?path=${encode(absolute(path))}&mkdirParents=true",
              content,
              "application/octet-stream",
              transferTimeout,
          )
      if (response.statusCode() !in okStatuses) throw failure("Writing $path", response)
    }

    private suspend fun readAbsolute(path: String): ByteArray? {
      val response =
          call("GET", "/v1/sprites/$name/fs/read?path=${encode(path)}", timeout = transferTimeout)
      return when (response.statusCode()) {
        okStatus -> response.body()
        notFoundStatus -> null
        else -> throw failure("Reading $path", response)
      }
    }

    private fun absolute(path: String) = if (path.startsWith("/")) path else "$workFolder/$path"
  }

  private suspend fun call(
      method: String,
      path: String,
      body: ByteArray? = null,
      contentType: String? = null,
      timeout: Duration,
  ): HttpResponse<ByteArray> {
    val builder =
        HttpRequest.newBuilder(URI.create(settings.baseUrl.trimEnd('/') + path))
            .timeout(timeout.toJavaDuration())
            .header("Authorization", "Bearer ${settings.token()}")
            .method(
                method,
                body?.let { HttpRequest.BodyPublishers.ofByteArray(it) }
                    ?: HttpRequest.BodyPublishers.noBody(),
            )
    contentType?.let { builder.header("Content-Type", it) }
    return try {
      withContext(Dispatchers.IO) {
        client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
      }
    } catch (e: IOException) {
      throw WorkspaceException("Reaching Sprites failed: ${e.message}", e)
    }
  }

  private fun failure(what: String, response: HttpResponse<ByteArray>) =
      WorkspaceException(
          "$what failed: Sprites answered ${response.statusCode()}: " +
              response.body().decodeToString().take(loggedLength)
      )

  companion object {
    const val provider = "sprites"
    private const val workFolder = "/home/sprite/work"
    private const val controlFolder = "/home/sprite/.codefarm"
    private const val okStatus = 200
    private const val createdStatus = 201
    private const val noContentStatus = 204
    private const val notFoundStatus = 404
    private val okStatuses = setOf(okStatus, createdStatus, noContentStatus)
    private const val timedOutCode = 124
    private const val killedCode = 137
    private const val loggedLength = 500
    private val connectTimeout = java.time.Duration.ofSeconds(10)
    private val apiTimeout = 1.minutes
    private val createTimeout = 10.minutes
    private val setupTimeout = 2.minutes
    private val transferTimeout = 5.minutes
    private val execSlack = 60.seconds

    private fun encode(text: String) = URLEncoder.encode(text, Charsets.UTF_8)

    /** The exit frame ends the exec response: the stream ID 3, then the exit code. */
    internal fun exitCodeOf(body: ByteArray): Int {
      if (body.size < 2 || body[body.size - 2] != exitStream) {
        throw WorkspaceException("The command's response had no exit code")
      }
      return body.last().toInt() and byteMask
    }

    private const val exitStream: Byte = 3
    private const val byteMask = 0xff
  }
}
