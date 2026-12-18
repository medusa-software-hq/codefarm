package software.medusa.codefarm.backend.worker.reviewer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.RunItem
import software.medusa.codefarm.backend.domain_logic.AiReviewContext
import software.medusa.codefarm.backend.worker.agent.AgentTools
import software.medusa.codefarm.backend.worker.agent.ToolSpec
import software.medusa.codefarm.backend.worker.agent.accepted
import software.medusa.codefarm.backend.worker.agent.unreadableArgumentsKey
import software.medusa.codefarm.backend.worker.github.CodeHost
import software.medusa.codefarm.backend.worker.github.CodeHostException
import software.medusa.codefarm.backend.worker.github.RepositorySnapshot

/** A call was wrong; the reviewer is told why. */
class ReviewToolException(message: String) : RuntimeException(message)

/**
 * The reviewer's tools: what a person sees on a pull request, read from Git at the submitted
 * commit, and the verdict. Close it to delete what it fetched.
 */
class ReviewerTools(
    private val context: AiReviewContext,
    private val codeHost: CodeHost,
    private val maxOutput: Int = defaultMaxOutput,
) : AgentTools, AutoCloseable {
  private val snapshots = mutableMapOf<RepositoryName, RepositorySnapshot>()

  override val specs = reviewerTools

  override val terminal = setOf(verdictTool)

  override suspend fun execute(call: RunItem.ToolCall, items: List<RunItem>): JsonElement =
      try {
        val arguments = call.arguments
        if (unreadableArgumentsKey in arguments) {
          throw ReviewToolException("The arguments must be a JSON object")
        }
        when (call.tool) {
          "readDiff" -> JsonPrimitive(limited(snapshot(arguments.string("repository")).diff()))
          "readFile" ->
              JsonPrimitive(
                  limited(
                      snapshot(arguments.string("repository")).readFile(arguments.string("path"))
                          ?: throw ReviewToolException("There's no such file at the commit")
                  )
              )
          "listFiles" ->
              JsonPrimitive(
                  snapshot(arguments.string("repository"))
                      .listFiles(arguments.optionalString("folder").orEmpty())
                      .joinToString("\n")
                      .ifEmpty { "No files." }
              )
          verdictTool -> verdict(arguments)
          else -> throw ReviewToolException("There's no tool named `${call.tool}`")
        }
      } catch (e: ReviewToolException) {
        JsonPrimitive("Error: ${e.message}")
      } catch (e: CodeHostException) {
        JsonPrimitive("Error: ${e.message}")
      }

  private fun verdict(arguments: JsonObject): JsonElement {
    val approved =
        (arguments["approved"] as? JsonPrimitive)?.booleanOrNull
            ?: throw ReviewToolException("`approved` must be a boolean")
    if (!approved && arguments.optionalString("feedback").isNullOrBlank()) {
      throw ReviewToolException("Say what must change in `feedback`")
    }
    return accepted
  }

  private suspend fun snapshot(name: String): RepositorySnapshot {
    val repository =
        context.repositories.firstOrNull { it.name.value.equals(name, ignoreCase = true) }
            ?: throw ReviewToolException(
                "The revision is in ${context.repositories.joinToString { "`${it.name.value}`" }}, " +
                    "not `$name`"
            )
    return snapshots[repository.name]
        ?: withContext(Dispatchers.IO) {
              codeHost.snapshot(repository.name, context.branch, repository.commit)
            }
            .also { snapshots[repository.name] = it }
  }

  private fun limited(text: String) =
      if (text.length <= maxOutput) text
      else text.take(maxOutput) + "\n… cut at $maxOutput characters; read files one by one."

  override fun close() {
    snapshots.values.forEach { it.close() }
  }

  companion object {
    const val verdictTool = "verdict"
    private const val defaultMaxOutput = 100_000
  }
}

private fun JsonObject.optionalString(name: String): String? {
  val value = get(name) ?: return null
  if (value is JsonNull) return null
  return (value as? JsonPrimitive)?.takeIf { it.isString }?.content
      ?: throw ReviewToolException("`$name` must be a string")
}

private fun JsonObject.string(name: String): String =
    optionalString(name) ?: throw ReviewToolException("`$name` must be a string")

private fun schema(
    required: List<Pair<String, JsonObject>>,
    optional: List<Pair<String, JsonObject>> = emptyList(),
) = buildJsonObject {
  put("type", JsonPrimitive("object"))
  put("properties", JsonObject((required + optional).toMap()))
  put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it.first)) } })
  put("additionalProperties", JsonPrimitive(false))
}

private fun property(type: String, description: String) = buildJsonObject {
  put("type", JsonPrimitive(type))
  put("description", JsonPrimitive(description))
}

private val repositoryProperty =
    "repository" to property("string", "The repository, as `owner/name`")

/** The reviewer's tools, described for the model. */
val reviewerTools =
    listOf(
        ToolSpec(
            "readDiff",
            "Reads what the revision changes in a repository, since it left the default branch, " +
                "as a unified diff.",
            schema(listOf(repositoryProperty)),
        ),
        ToolSpec(
            "readFile",
            "Reads a file of a repository at the submitted commit.",
            schema(
                listOf(
                    repositoryProperty,
                    "path" to property("string", "The file's path in the repository"),
                )
            ),
        ),
        ToolSpec(
            "listFiles",
            "Lists the files of a repository at the submitted commit.",
            schema(
                listOf(repositoryProperty),
                listOf("folder" to property("string", "Only those under this folder")),
            ),
        ),
        ToolSpec(
            ReviewerTools.verdictTool,
            "Ends the review with its verdict.",
            schema(
                listOf("approved" to property("boolean", "Whether a person should review it now")),
                listOf(
                    "feedback" to
                        property(
                            "string",
                            "What must change, and why, in Markdown; required unless approved",
                        )
                ),
            ),
        ),
    )
