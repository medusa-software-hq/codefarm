package software.medusa.codefarm.backend.worker.implementer

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import software.medusa.codefarm.backend.worker.agent.ToolSpec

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

private fun runTool(limits: AttemptLimits) =
    ToolSpec(
        "run",
        "Runs a command with Bash in the workspace, answering its exit code and the end of " +
            "what it printed. Kills it after ${limits.commandTimeout.inWholeMinutes} minutes. " +
            "Use it to explore, build, test and commit.",
        schema(
            listOf("command" to property("string", "The command")),
            listOf(
                "directory" to
                    property(
                        "string",
                        "Where to run it, relative to the working folder, like `owner/name`; " +
                            "the working folder if left out",
                    )
            ),
        ),
    )

private val pathProperty = "path" to property("string", "The path, like `owner/name/README.md`")

private val fileTools =
    listOf(
        ToolSpec("readFile", "Reads a file in the workspace.", schema(listOf(pathProperty))),
        ToolSpec(
            "writeFile",
            "Writes a file in the workspace, and the folders it's in, replacing it if it exists.",
            schema(
                listOf(pathProperty, "content" to property("string", "The file's whole content"))
            ),
        ),
    )

private val pullRequestTools =
    listOf(
        ToolSpec(
            "createPullRequest",
            "Pushes the commit checked out in a repository to the task's branch, and opens a " +
                "draft pull request from it, or updates the open one's title and description. " +
                "Commit everything first. Call it early, so CI runs.",
            schema(
                listOf(
                    repositoryProperty,
                    "title" to property("string", "The pull request's title"),
                    "description" to
                        property("string", "The pull request's description, in Markdown"),
                )
            ),
        ),
        ToolSpec(
            "push",
            "Pushes the commit checked out in a repository to the task's branch, updating its " +
                "pull request. Commit everything first.",
            schema(listOf(repositoryProperty)),
        ),
        ToolSpec(
            "waitForCi",
            "Waits until CI has a result on the last commit pushed to every pull request, and " +
                "says what passed and what failed.",
            schema(emptyList()),
        ),
    )

private val submitSpec =
    ToolSpec(
        ImplementerTools.submitTool,
        "Ends the attempt with its summary. Refused unless CI is green on the last commit " +
            "pushed to every pull request, and every commit was pushed.",
        schema(
            listOf(
                "summary" to
                    property(
                        "string",
                        "What you did, and anything a reviewer should know, in Markdown",
                    )
            ),
            listOf(
                "ignoreCi" to
                    property(
                        "boolean",
                        "Submit although CI isn't green, for a reason outside the task, given in " +
                            "the summary",
                    )
            ),
        ),
    )

private val answerSpec =
    ToolSpec(
        ImplementerTools.answerTool,
        "Answers the person's question about your submitted attempt, and ends the run. Only " +
            "when you're asked a question.",
        schema(listOf("answer" to property("string", "The answer, in Markdown"))),
    )

/**
 * The implementer's tools, described for the model; the same in every mode, so the prefix stays.
 */
fun implementerTools(limits: AttemptLimits): List<ToolSpec> =
    listOf(runTool(limits)) + fileTools + pullRequestTools + submitSpec + answerSpec
