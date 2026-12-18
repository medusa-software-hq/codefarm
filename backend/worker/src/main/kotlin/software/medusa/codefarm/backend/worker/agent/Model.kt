package software.medusa.codefarm.backend.worker.agent

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** A message in the OpenAI-compatible chat shape, as rendered for the model. */
@Serializable
data class ChatMessage(
    val role: String,
    val content: String? = null,
    @SerialName("tool_calls") val toolCalls: List<ChatToolCall>? = null,
    @SerialName("tool_call_id") val toolCallId: String? = null,
)

@Serializable
data class ChatToolCall(
    val id: String,
    val function: ChatFunctionCall,
    val type: String = "function",
)

@Serializable data class ChatFunctionCall(val name: String, val arguments: String)

/** A tool the model may call, described for it; [parameters] is a JSON schema. */
@Serializable
data class ToolSpec(val name: String, val description: String, val parameters: JsonObject)

/** A tool call as the model wrote it: [arguments] is its JSON text, maybe not valid. */
data class ModelToolCall(val name: String, val arguments: String)

/** What the model produced in one turn. */
data class ModelTurn(val text: String?, val reasoning: String?, val toolCalls: List<ModelToolCall>)

/** The model; a call is an external call, so it's suspending and never inside a transaction. */
fun interface Model {
  suspend fun complete(messages: List<ChatMessage>, tools: List<ToolSpec>): ModelTurn
}

/** Asking the model failed; the job is retried. */
class ModelException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Where the model is: any API compatible with OpenAI's chat completions, like OpenRouter's. */
data class ModelSettings(
    val apiKey: () -> String,
    val model: String = "deepseek/deepseek-v4-flash",
    val baseUrl: String = "https://openrouter.ai/api/v1",
)

/** The model the worker asks: `CODEFARM_MODEL`, or the default, through OpenRouter. */
fun modelSettings(apiKey: () -> String): ModelSettings =
    System.getenv("CODEFARM_MODEL")?.takeIf { it.isNotBlank() }?.let { ModelSettings(apiKey, it) }
        ?: ModelSettings(apiKey)

/** A model behind a chat completions API. Not streamed: run items are saved per turn. */
class ChatCompletionsModel(private val settings: ModelSettings) : Model {
  private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

  override suspend fun complete(messages: List<ChatMessage>, tools: List<ToolSpec>): ModelTurn {
    val body =
        json.encodeToString(
            Request.serializer(),
            Request(settings.model, messages, tools.map { RequestTool(function = it) }),
        )
    val request =
        HttpRequest.newBuilder(URI.create("${settings.baseUrl.trimEnd('/')}/chat/completions"))
            .timeout(requestTimeout)
            .header("Authorization", "Bearer ${settings.apiKey()}")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
    val response =
        withContext(Dispatchers.IO) { client.send(request, HttpResponse.BodyHandlers.ofString()) }
    if (response.statusCode() != okStatus) {
      throw ModelException(
          "The model's API answered ${response.statusCode()}: ${response.body().take(loggedLength)}"
      )
    }
    val answer = json.decodeFromString(Response.serializer(), response.body())
    answer.error?.let { throw ModelException("The model's API failed: ${it.message}") }
    val message =
        answer.choices.firstOrNull()?.message
            ?: throw ModelException("The model's API answered no choice")
    return ModelTurn(
        text = message.content?.takeIf { it.isNotBlank() },
        reasoning = message.reasoning?.takeIf { it.isNotBlank() },
        toolCalls =
            message.toolCalls.orEmpty().map {
              ModelToolCall(it.function.name, it.function.arguments.ifBlank { "{}" })
            },
    )
  }

  @Serializable
  private data class Request(
      val model: String,
      val messages: List<ChatMessage>,
      val tools: List<RequestTool>,
  )

  @Serializable
  private data class RequestTool(val function: ToolSpec, val type: String = "function")

  @Serializable
  private data class Response(
      val choices: List<Choice> = emptyList(),
      val error: ResponseError? = null,
  )

  @Serializable private data class Choice(val message: ResponseMessage? = null)

  @Serializable
  private data class ResponseMessage(
      val content: String? = null,
      val reasoning: String? = null,
      @SerialName("tool_calls") val toolCalls: List<ChatToolCall>? = null,
  )

  @Serializable private data class ResponseError(val message: String? = null)

  private companion object {
    const val okStatus = 200
    const val loggedLength = 500
    val requestTimeout: Duration = Duration.ofMinutes(5)
    val json = Json {
      ignoreUnknownKeys = true
      explicitNulls = false
      encodeDefaults = true
    }
  }
}
