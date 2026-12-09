package software.medusa.codefarm.origin.service

import io.micronaut.context.annotation.ConfigurationProperties

/**
 * Where the service asks its questions: any API compatible with OpenAI's chat completions, like
 * OpenRouter's. The key is given either directly, as locally, or as a file the cluster mounts from
 * Secret Manager, which is read again on every question, so a rotated key is picked up.
 */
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

@ConfigurationProperties("codefarm.llm")
class LlmConfiguration {
  /** The API's base URL, under which `/chat/completions` is. */
  var baseUrl: String = "https://openrouter.ai/api/v1"

  /** The model to ask, as the API names it. */
  var model: String = "deepseek/deepseek-v4-flash"

  /** The API key itself, e.g. from `CODEFARM_LLM_API_KEY` locally. */
  var apiKey: String? = null

  /** A file holding the API key, e.g. one mounted from Secret Manager. */
  var apiKeyFile: String? = null

  /** What the model is told before every conversation; none if blank. */
  var systemPrompt: String? = defaultSystemPrompt
}
