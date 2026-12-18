package software.medusa.codefarm.backend.worker.implementer

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.RunItem
import software.medusa.codefarm.backend.domain_logic.AttemptContext
import software.medusa.codefarm.backend.domain_logic.CiService
import software.medusa.codefarm.backend.domain_logic.CompleteAttemptOutcome
import software.medusa.codefarm.backend.domain_logic.JobClaim
import software.medusa.codefarm.backend.domain_logic.WorkService
import software.medusa.codefarm.backend.worker.agent.AgentTools
import software.medusa.codefarm.backend.worker.agent.ToolSpec
import software.medusa.codefarm.backend.worker.agent.accepted
import software.medusa.codefarm.backend.worker.agent.unreadableArgumentsKey
import software.medusa.codefarm.backend.worker.github.CodeHost
import software.medusa.codefarm.backend.worker.github.CodeHostException
import software.medusa.codefarm.backend.worker.workspace.Workspace

/** Limits that keep an attempt from going on forever. */
data class AttemptLimits(
    val commandTimeout: Duration = 10.minutes,
    val maxPushes: Int = 30,
    /** How long one waitForCi call waits. */
    val ciWait: Duration = 30.minutes,
    /** How long a commit may go without any check before the agent is told it may have no CI. */
    val noCiAfter: Duration = 10.minutes,
    /** How often GitHub is asked directly, in case a webhook got lost. */
    val ciPollInterval: Duration = 1.minutes,
    val maxFileLength: Int = 200_000,
)

/**
 * What a run of the implementer is for: an attempt at the task, or an answer to a question about a
 * submitted attempt, which explores without changing the work.
 */
enum class ImplementerMode {
  Attempt,
  Answer,
}

/** A call was wrong, or failed in a way the agent can act on; it's told why. */
class ToolException(message: String) : RuntimeException(message)

/** The implementer's tools in an attempt: the workspace, GitHub through our own access, and CI. */
class ImplementerTools(
    claim: JobClaim,
    private val context: AttemptContext,
    private val workspace: Workspace,
    codeHost: CodeHost,
    private val work: WorkService,
    ci: CiService,
    private val limits: AttemptLimits = AttemptLimits(),
    private val mode: ImplementerMode = ImplementerMode.Attempt,
) : AgentTools {
  private val pullRequests = PullRequests(claim, context, workspace, codeHost, work, limits)
  private val ciWaiter = CiWaiter(codeHost, ci, limits)

  override val specs: List<ToolSpec> = implementerTools(limits)

  override val terminal = setOf(submitTool, answerTool)

  override suspend fun execute(call: RunItem.ToolCall, items: List<RunItem>): JsonElement =
      try {
        val arguments = call.arguments
        if (unreadableArgumentsKey in arguments) {
          throw ToolException("The arguments must be a JSON object")
        }
        refusal(call.tool)?.let { throw ToolException(it) }
        when (call.tool) {
          submitTool -> submit(arguments.optionalBoolean("ignoreCi") ?: false)
          answerTool -> answer(arguments.string("answer"))
          else -> JsonPrimitive(execute(call.tool, arguments, items))
        }
      } catch (e: ToolException) {
        JsonPrimitive("Error: ${e.message}")
      } catch (e: CodeHostException) {
        JsonPrimitive("Error: ${e.message}")
      }

  private suspend fun execute(tool: String, arguments: JsonObject, items: List<RunItem>): String =
      when (tool) {
        "run" -> run(arguments.string("command"), arguments.optionalString("directory"))
        "readFile" -> readFile(arguments.string("path"))
        "writeFile" -> writeFile(arguments.string("path"), arguments.string("content"))
        "createPullRequest" ->
            pullRequests.create(
                items,
                repositoryOf(arguments.string("repository")),
                arguments.string("title"),
                arguments.string("description"),
            )
        "push" -> pullRequests.push(items, repositoryOf(arguments.string("repository")))
        "waitForCi" ->
            pullRequests.pushed
                .ifEmpty {
                  throw ToolException("Nothing was pushed yet: call createPullRequest first")
                }
                .let { ciWaiter.waitForCi(it) }
        else -> throw ToolException("There's no tool named `$tool`")
      }

  /** Why [tool] can't be called in this mode; null if it can. */
  private fun refusal(tool: String): String? =
      when (mode) {
        ImplementerMode.Attempt ->
            "There's no question to answer: answer is only for questions about a submitted attempt"
                .takeIf { tool == answerTool }
        ImplementerMode.Answer ->
            ("The attempt was submitted, so its work can't change now: explore with run and " +
                    "readFile, and reply with answer")
                .takeIf { tool in workTools }
      }

  private fun answer(text: String): JsonElement {
    if (text.isBlank()) throw ToolException("The answer is empty")
    return accepted
  }

  private suspend fun run(command: String, directory: String?): String {
    val result = workspace.run(command, directory ?: ".", limits.commandTimeout)
    val status =
        result.exitCode?.let { "Exit code $it" }
            ?: "Killed after ${limits.commandTimeout.inWholeMinutes} minutes"
    return if (result.output.isEmpty()) status else "$status\n${result.output}"
  }

  private suspend fun readFile(path: String): String {
    val bytes = workspace.readFile(path) ?: throw ToolException("There's no file at `$path`")
    if (bytes.size > limits.maxFileLength) {
      throw ToolException(
          "The file has ${bytes.size} bytes, more than ${limits.maxFileLength}: read parts of it " +
              "with run, e.g. sed -n"
      )
    }
    return bytes.decodeToString()
  }

  private suspend fun writeFile(path: String, content: String): String {
    if (content.length > limits.maxFileLength) {
      throw ToolException("A file may have at most ${limits.maxFileLength} characters")
    }
    workspace.writeFile(path, content.toByteArray())
    return "Wrote `$path`."
  }

  /** [accepted], or why not, as the agent reads it. */
  private suspend fun submit(ignoreCi: Boolean): JsonElement {
    pullRequests.unpushed()?.let { throw ToolException(it) }
    val outcome = withContext(Dispatchers.IO) { work.checkSubmission(context.attemptId, ignoreCi) }
    return when (outcome) {
      CompleteAttemptOutcome.Completed,
      CompleteAttemptOutcome.Gone -> accepted
      is CompleteAttemptOutcome.NothingPushed ->
          throw ToolException(
              "nothing was pushed; open a pull request with createPullRequest first"
          )
      is CompleteAttemptOutcome.CiNotGreen ->
          throw ToolException(
              "CI isn't green: " +
                  outcome.states.entries.joinToString {
                    "`${it.key.value}` ${it.value?.name?.lowercase() ?: "unknown"}"
                  } +
                  ". Call waitForCi, fix what fails, or submit with ignoreCi and say why."
          )
    }
  }

  private fun repositoryOf(name: String): RepositoryName =
      context.repositories.firstOrNull { it.name.value.equals(name, ignoreCase = true) }?.name
          ?: throw ToolException(
              "The task works on ${context.repositories.joinToString { "`${it.name.value}`" }}, " +
                  "not `$name`"
          )

  companion object {
    const val submitTool = "submit"
    const val answerTool = "answer"
    private val workTools = setOf("writeFile", "createPullRequest", "push", "waitForCi", submitTool)
    const val transferFolder = ".codefarm"
    val stepTimeout = 2.minutes
  }
}

private fun JsonObject.optionalString(name: String): String? {
  val value = get(name) ?: return null
  if (value is JsonNull) return null
  return (value as? JsonPrimitive)?.takeIf { it.isString }?.content
      ?: throw ToolException("`$name` must be a string")
}

private fun JsonObject.string(name: String): String =
    optionalString(name) ?: throw ToolException("`$name` must be a string")

private fun JsonObject.optionalBoolean(name: String): Boolean? =
    get(name)?.let {
      (it as? JsonPrimitive)?.booleanOrNull ?: throw ToolException("`$name` must be a boolean")
    }
