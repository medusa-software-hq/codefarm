package software.medusa.codefarm.backend.worker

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
)
