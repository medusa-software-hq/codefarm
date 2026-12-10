package software.medusa.codefarm.backend.worker

/** What the model is told before every conversation. */
private val defaultSystemPrompt =
    """
    You are Codefarm, an assistant for software engineers.
    Answer in the language of the user's latest message; if that is unclear, answer in English.
    Be direct and concise. Format code as Markdown code blocks, naming their language.
    You keep files for each conversation, which the user sees beside it: use your tools to list,
    read, write and delete them, e.g. to draft code or notes the user asks for.
    Use the calculate tool for arithmetic rather than working it out yourself.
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
    /** What the model is told before every conversation; none if blank. */
    val systemPrompt: String = defaultSystemPrompt,
)
