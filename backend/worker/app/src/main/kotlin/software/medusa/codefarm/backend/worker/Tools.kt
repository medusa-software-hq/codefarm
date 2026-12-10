package software.medusa.codefarm.backend.worker

import io.micronaut.core.type.Argument
import io.micronaut.serde.ObjectMapper
import java.io.IOException
import java.nio.file.Files
import java.time.Duration
import software.medusa.codefarm.backend.storage.ClaimedJob
import software.medusa.codefarm.backend.storage.JobStore
import software.medusa.codefarm.backend.storage.TaskToRun
import software.medusa.codefarm.backend.storage.ToolCall

/** The longest file the agent may write at once. */
private const val maxFileLength = 200_000

/** How long a command may run before it's killed. */
private val commandTimeout = Duration.ofMinutes(10)

/** How long a step of the worker's own in the sandbox, like checking a repository, may run. */
private val stepTimeout = Duration.ofMinutes(2)

/** Who the agent's commits are by. */
private const val commitEmail = "codefarm@medusa.software"

/** Where the worker keeps what it moves in and out of the sandbox, within its workspace. */
private const val transferDirectory = ".codefarm"

private fun property(type: String, description: String) =
    mapOf("type" to type, "description" to description)

private fun parameters(
    required: List<Pair<String, Map<String, String>>>,
    optional: List<Pair<String, Map<String, String>>> = emptyList(),
) =
    mapOf(
        "type" to "object",
        "properties" to (required + optional).toMap(),
        "required" to required.map { it.first },
        "additionalProperties" to false,
    )

private val pathProperty =
    "path" to
        property(
            "string",
            "The file's path, relative to the workspace, like `owner/name/README.md`",
        )

private val argumentsType = Argument.mapOf(String::class.java, Any::class.java)

/** A tool was called wrongly, or failed; the model is told why, so it can call it again. */
class ToolException(message: String) : RuntimeException(message)

/** Quotes [text] for Bash, as one word. */
fun shellQuoted(text: String) = "'${text.replace("'", "'\\''")}'"

/** What the model may call, described for it. */
val toolDefinitions =
    listOf(
        ToolDefinition(
            ToolFunction(
                "run",
                "Runs a command with Bash in the sandbox, answering its exit code and the end of " +
                    "what it printed. Kills it after ${commandTimeout.toMinutes()} minutes. " +
                    "Use it to explore, build, test and commit.",
                parameters(
                    listOf("command" to property("string", "The command")),
                    listOf(
                        "directory" to
                            property(
                                "string",
                                "Where to run it, relative to the workspace, like `owner/name`; " +
                                    "the workspace itself if left out",
                            )
                    ),
                ),
            )
        ),
        ToolDefinition(
            ToolFunction(
                "read_file",
                "Reads a file in the sandbox.",
                parameters(listOf(pathProperty)),
            )
        ),
        ToolDefinition(
            ToolFunction(
                "write_file",
                "Writes a file in the sandbox, and the folders it's in, replacing it if it exists.",
                parameters(
                    listOf(
                        pathProperty,
                        "content" to property("string", "The file's whole content"),
                    )
                ),
            )
        ),
        ToolDefinition(
            ToolFunction(
                "publish",
                "Publishes the commit checked out in a repository: pushes it to the task's " +
                    "branch, replacing what was there, and opens a pull request from that branch " +
                    "unless one is open. Commit everything first. Call it again to publish later " +
                    "commits to the same pull request.",
                parameters(
                    listOf(
                        "repository" to property("string", "The repository, like `owner/name`"),
                        "title" to property("string", "The pull request's title"),
                        "description" to
                            property("string", "The pull request's description, in Markdown"),
                    )
                ),
            )
        ),
    )

/**
 * What the agent can do on a run of a task, besides answering: work in the task's [sandbox], and
 * publish what it committed there, which the worker does with its own access to the [codeHost].
 */
class Tools(
    private val job: ClaimedJob,
    private val task: TaskToRun,
    private val sandbox: Sandbox,
    private val codeHost: CodeHost,
    private val jobStore: JobStore,
    /** Tells the person what's being done, before the agent starts. */
    private val onStep: (String) -> Unit = {},
    private val objectMapper: ObjectMapper = ObjectMapper.getDefault(),
) {
  /**
   * Brings each of the task's repositories into the sandbox, at `owner/name`, unless it's there,
   * e.g. as the last worker left it: at the task's branch if it was published, or the default
   * branch, with the task's branch checked out.
   */
  fun prepare() {
    for (repository in task.repositories.map { it.name }) {
      val present = sandbox.run("test -d ${shellQuoted("$repository/.git")}", timeout = stepTimeout)
      if (present.exitCode == 0) continue

      onStep("Cloning $repository")
      val bundle = Files.createTempFile("codefarm-", ".bundle")
      try {
        val branch = codeHost.bundle(repository, task.branch, bundle)
        val inSandbox = "$transferDirectory/${repository.replace('/', '-')}.bundle"
        sandbox.copyIn(bundle, inSandbox)
        val cloned =
            sandbox.run(
                listOf(
                        "git clone --quiet --branch ${shellQuoted(branch)} " +
                            "${shellQuoted(inSandbox)} ${shellQuoted(repository)}",
                        "git -C ${shellQuoted(repository)} checkout --quiet -B " +
                            shellQuoted(task.branch),
                        // Commits are Codefarm's: it publishes them, crediting whoever asked
                        "git -C ${shellQuoted(repository)} config user.name Codefarm",
                        "git -C ${shellQuoted(repository)} config user.email $commitEmail",
                        "git -C ${shellQuoted(repository)} config commit.gpgsign false",
                        "git -C ${shellQuoted(repository)} remote set-url origin " +
                            shellQuoted(codeHost.cloneUrl(repository)),
                        "rm ${shellQuoted(inSandbox)}",
                    )
                    .joinToString(" && "),
                timeout = commandTimeout,
            )
        if (cloned.exitCode != 0) {
          throw SandboxException("Cloning `$repository` failed: ${cloned.output}")
        }
      } finally {
        Files.deleteIfExists(bundle)
      }
    }
  }

  /** Runs a call of a tool, answering with what the model is told back. */
  fun call(call: ToolCall): String =
      try {
        val arguments = argumentsOf(call)
        when (call.function.name) {
          "run" -> run(stringIn(arguments, "command"), optionalStringIn(arguments, "directory"))
          "read_file" -> sandbox.readFile(stringIn(arguments, "path"))
          "write_file" -> writeFile(stringIn(arguments, "path"), stringIn(arguments, "content"))
          "publish" ->
              publish(
                  stringIn(arguments, "repository"),
                  stringIn(arguments, "title"),
                  stringIn(arguments, "description"),
              )
          else -> throw ToolException("There's no tool named `${call.function.name}`")
        }
      } catch (exception: ToolException) {
        "Error: ${exception.message}"
      } catch (exception: CodeHostException) {
        "Error: ${exception.message}"
      }

  private fun run(command: String, directory: String?): String {
    val result = sandbox.run(command, directory ?: ".", commandTimeout)
    result.error?.let { throw ToolException(it) }
    val status =
        result.exitCode?.let { "Exit code $it" }
            ?: "Killed after ${commandTimeout.toMinutes()} minutes"
    return if (result.output.isEmpty()) status else "$status\n${result.output}"
  }

  private fun writeFile(path: String, content: String): String {
    if (content.length > maxFileLength) {
      throw ToolException("A file may have at most $maxFileLength characters")
    }
    sandbox.writeFile(path, content)
    return "Wrote `$path`."
  }

  private fun publish(repository: String, title: String, description: String): String {
    if (task.repositories.none { it.name == repository }) {
      throw ToolException(
          "The task works on ${task.repositories.joinToString { "`${it.name}`" }}, " +
              "not `$repository`"
      )
    }

    val directory = shellQuoted(repository)
    val changes = sandbox.run("git -C $directory status --porcelain", timeout = stepTimeout)
    if (changes.exitCode != 0) throw ToolException("Reading the changes failed: ${changes.output}")
    if (changes.output.isNotBlank()) {
      throw ToolException("Commit or discard these changes first:\n${changes.output}")
    }

    val inSandbox = "$transferDirectory/publish.bundle"
    val bundled =
        sandbox.run(
            "mkdir -p $transferDirectory && " +
                "git -C $directory bundle create --quiet \"${'$'}PWD/$inSandbox\" HEAD",
            timeout = commandTimeout,
        )
    if (bundled.exitCode != 0) throw ToolException("Bundling the commit failed: ${bundled.output}")

    val bundle = Files.createTempFile("codefarm-", ".bundle")
    try {
      sandbox.copyOut(inSandbox, bundle)
      val url = codeHost.publish(repository, bundle, task.branch, title, description)
      jobStore.setPullRequest(job, repository, url)
      return "Published to `${task.branch}`: $url"
    } finally {
      Files.deleteIfExists(bundle)
    }
  }

  private fun argumentsOf(call: ToolCall): Map<String, Any?> =
      try {
        objectMapper.readValue(call.function.arguments, argumentsType) ?: emptyMap()
      } catch (_: IOException) {
        throw ToolException("The arguments aren't a JSON object")
      }

  private fun stringIn(arguments: Map<String, Any?>, name: String): String =
      optionalStringIn(arguments, name) ?: throw ToolException("`$name` must be a string")

  private fun optionalStringIn(arguments: Map<String, Any?>, name: String): String? =
      when (val value = arguments[name]) {
        null -> null
        is String -> value
        else -> throw ToolException("`$name` must be a string")
      }
}
