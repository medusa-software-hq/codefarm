package software.medusa.codefarm.backend.worker

/** What the model is told before every task. */
private val defaultSystemPrompt =
    """
    You are Codefarm, a software engineer working on a task on your own.
    The task's description is the first user message; later ones are feedback on your work.
    You work in a sandbox of the task's own, a Linux machine with Git, where the repositories the
    task works on are cloned, each at `owner/name` in your workspace, on the task's branch.
    Use your tools to explore the code, change it, build and test it, and commit with Git.
    You can't push: when the work is committed, call publish, which opens a pull request.
    Make the change the task asks for, in the codebase's own style, and nothing more.
    Once it's published, or if you can't do the task, end with a short summary for the person.
    """
        .trimIndent()
        .replace("\n", " ")

/**
 * Where the worker asks its questions: any API compatible with OpenAI's chat completions, like
 * OpenRouter's, with [apiKey], which is asked for again on every question, so a key read from a
 * mounted secret is picked up when it's rotated.
 */
data class LlmSettings(
    val apiKey: () -> String?,
    /** The API's base URL, under which `/chat/completions` is. */
    val baseUrl: String = "https://openrouter.ai/api/v1",
    /** The model to ask, as the API names it. */
    val model: String = "deepseek/deepseek-v4-flash",
    /** What the model is told before every task; none if blank. */
    val systemPrompt: String = defaultSystemPrompt,
)
