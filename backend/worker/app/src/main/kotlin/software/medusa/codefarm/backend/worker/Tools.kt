package software.medusa.codefarm.backend.worker

import io.micronaut.core.type.Argument
import io.micronaut.serde.ObjectMapper
import java.io.IOException
import java.nio.file.Files
import java.time.Duration
import software.medusa.codefarm.backend.storage.ClaimedJob
import software.medusa.codefarm.backend.storage.JobProgress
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

private val runTool =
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
    )

private val readFileTool =
    ToolDefinition(
        ToolFunction("read_file", "Reads a file in the sandbox.", parameters(listOf(pathProperty)))
    )

private val writeFileTool =
    ToolDefinition(
        ToolFunction(
            "write_file",
            "Writes a file in the sandbox, and the folders it's in, replacing it if it exists.",
            parameters(
                listOf(pathProperty, "content" to property("string", "The file's whole content"))
            ),
        )
    )

private val submitTool =
    ToolDefinition(
        ToolFunction(
            "submit",
            "Submits the commit checked out in a repository as the task's work there: pushes it " +
                "to the task's branch, replacing what was there. Commit everything first. Once " +
                "the run ends, the work is reviewed if the task asks for it, then published as a " +
                "pull request with this title and description. Call it again to submit later " +
                "commits.",
            parameters(
                listOf(
                    "repository" to property("string", "The repository, like `owner/name`"),
                    "title" to property("string", "The pull request's title"),
                    "description" to
                        property("string", "The pull request's description, in Markdown"),
                )
            ),
        )
    )

private val approveTool =
    ToolDefinition(
        ToolFunction(
            "approve",
            "Approves the work, to be published. Ends the review.",
            parameters(listOf("summary" to property("string", "What you checked, briefly"))),
        )
    )

private val requestChangesTool =
    ToolDefinition(
        ToolFunction(
            "request_changes",
            "Sends the work back to the agent, to change as you say. Ends the review.",
            parameters(
                listOf("feedback" to property("string", "What must change, and why, in Markdown"))
            ),
        )
    )

/** What the model may call in a job of [kind], described for it. */
fun toolDefinitionsFor(kind: String): List<ToolDefinition> =
    when (kind) {
      "work" -> listOf(runTool, readFileTool, writeFileTool, submitTool)
      "review" -> listOf(runTool, readFileTool, approveTool, requestChangesTool)
      else -> error("A job of kind `$kind` runs no agent")
    }

/**
 * What the agent can do in a job, besides answering: work in the job's [sandbox], and, working on
 * the task, submit what it committed there, which the worker pushes with its own access to the
 * [codeHost], or, reviewing it, conclude the review.
 */
class Tools(
    private val job: ClaimedJob,
    private val task: TaskToRun,
    private val sandbox: Sandbox,
    private val codeHost: CodeHost,
    private val progress: JobProgress,
    /** Tells the person what's being done, before the agent starts. */
    private val onStep: (String) -> Unit = {},
    private val objectMapper: ObjectMapper = ObjectMapper.getDefault(),
) {
  /**
   * Brings each of the task's repositories into the sandbox, at `owner/name`, unless it's there,
   * e.g. as the last worker left it, with the task's branch checked out and `origin/HEAD` naming
   * the default branch. The task's branch is as work was last submitted to it, or, before any was,
   * the default branch with the work of the tasks it depends on merged in.
   */
  fun prepare() {
    for (repository in task.repositories.map { it.name }) {
      val present = sandbox.run("test -d ${shellQuoted("$repository/.git")}", timeout = stepTimeout)
      if (present.exitCode == 0) continue

      onStep("Cloning $repository")
      val dependencies =
          task.dependencies.filter { repository in it.repositories }.map { it.branch }
      val bundle = Files.createTempFile("codefarm-", ".bundle")
      try {
        val bundled = codeHost.bundle(repository, listOf(task.branch) + dependencies, bundle)
        val submitted = task.branch in bundled.branches
        val inSandbox = "$transferDirectory/${repository.replace('/', '-')}.bundle"
        sandbox.copyIn(bundle, inSandbox)
        val git = "git -C ${shellQuoted(repository)}"
        val cloned =
            sandbox.run(
                listOf(
                        "git clone --quiet --branch " +
                            shellQuoted(if (submitted) task.branch else bundled.defaultBranch) +
                            " ${shellQuoted(inSandbox)} ${shellQuoted(repository)}",
                        "$git checkout --quiet -B ${shellQuoted(task.branch)}",
                        "$git symbolic-ref refs/remotes/origin/HEAD " +
                            shellQuoted("refs/remotes/origin/${bundled.defaultBranch}"),
                        // Commits are Codefarm's: it publishes them, crediting whoever asked
                        "$git config user.name Codefarm",
                        "$git config user.email $commitEmail",
                        "$git config commit.gpgsign false",
                        "$git remote set-url origin ${shellQuoted(codeHost.cloneUrl(repository))}",
                        "rm ${shellQuoted(inSandbox)}",
                    )
                    .joinToString(" && "),
                timeout = commandTimeout,
            )
        if (cloned.exitCode != 0) {
          throw SandboxException("Cloning `$repository` failed: ${cloned.output}")
        }
        if (!submitted) merge(repository, dependencies.filter { it in bundled.branches })
      } finally {
        Files.deleteIfExists(bundle)
      }
    }
  }

  /**
   * Merges the work of the tasks it depends on, on their [branches], into the task's branch. A
   * merge that conflicts is left for the agent to resolve.
   */
  private fun merge(repository: String, branches: List<String>) {
    if (branches.isEmpty()) return
    sandbox.run(
        "git -C ${shellQuoted(repository)} merge --quiet --no-edit " +
            branches.joinToString(" ") { shellQuoted("origin/$it") },
        timeout = commandTimeout,
    )
  }

  /** The repositories where merging the work of the tasks it depends on conflicted, unresolved. */
  fun conflicted(): List<String> =
      task.repositories
          .map { it.name }
          .filter {
            sandbox
                .run(
                    "git -C ${shellQuoted(it)} rev-parse -q --verify MERGE_HEAD",
                    timeout = stepTimeout,
                )
                .exitCode == 0
          }

  /** Runs a call of a tool, answering with what the model is told back. */
  fun call(call: ToolCall): String =
      try {
        if (toolDefinitionsFor(job.kind).none { it.function.name == call.function.name }) {
          throw ToolException("There's no tool named `${call.function.name}`")
        }
        val arguments = argumentsOf(call)
        when (call.function.name) {
          "run" -> run(stringIn(arguments, "command"), optionalStringIn(arguments, "directory"))
          "read_file" -> sandbox.readFile(stringIn(arguments, "path"))
          "write_file" -> writeFile(stringIn(arguments, "path"), stringIn(arguments, "content"))
          "submit" ->
              submit(
                  stringIn(arguments, "repository"),
                  stringIn(arguments, "title"),
                  stringIn(arguments, "description"),
              )
          "approve" -> conclude(approved = true, stringIn(arguments, "summary"))
          "request_changes" -> conclude(approved = false, stringIn(arguments, "feedback"))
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

  private fun submit(repository: String, title: String, description: String): String {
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
      codeHost.push(repository, bundle, task.branch)
      if (!progress.setSubmitted(job, repository, title, description)) throw CancelledException()
      return "Submitted to `${task.branch}`."
    } finally {
      Files.deleteIfExists(bundle)
    }
  }

  private fun conclude(approved: Boolean, text: String): String {
    if (!progress.setVerdict(job, approved, text)) throw CancelledException()
    return if (approved) "Approved." else "Sent back to the agent."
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
