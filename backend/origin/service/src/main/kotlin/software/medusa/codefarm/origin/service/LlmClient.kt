package software.medusa.codefarm.origin.service

import io.micronaut.serde.ObjectMapper
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.stream.Stream

@Serdeable data class ChatMessage(val role: String, val content: String?)

@Serdeable
data class ChatCompletionRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val stream: Boolean,
)

@Serdeable data class ChatCompletionDelta(val content: String?)

@Serdeable data class ChatCompletionChunkChoice(val delta: ChatCompletionDelta?)

@Serdeable data class ChatCompletionError(val message: String?)

/** One server-sent event of a streamed completion: a piece of the answer, or an error. */
@Serdeable
data class ChatCompletionChunk(
    val choices: List<ChatCompletionChunkChoice>?,
    val error: ChatCompletionError?,
)

/** The service has no API key to ask with. */
class LlmNotConfiguredException : RuntimeException("No API key is configured")

/** The API didn't answer as expected. */
class LlmFailedException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

/**
 * An answer as the model writes it: pieces of its text, read from the API as they come. Closing it
 * stops reading, e.g. when the caller goes away.
 */
class ChatReply(private val body: InputStream, val pieces: Stream<String>) : AutoCloseable {
  override fun close() {
    pieces.close()
    body.close()
  }
}

private const val okStatus = 200

/** How much of a failed answer's body to log. */
private const val loggedBodyLength = 500

/** How long the model may think before it starts answering. */
private val requestTimeout = Duration.ofMinutes(2)

private const val dataPrefix = "data:"

private const val doneData = "[DONE]"

/** Asks the configured model through its chat completions API. */
@Singleton
class LlmClient(
    private val configuration: LlmConfiguration,
    private val objectMapper: ObjectMapper,
) {
  private val httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

  /**
   * Continues a conversation of `user` and `assistant` messages, after the configured system
   * prompt. Returns once the API has accepted the request; the answer then streams in.
   */
  fun chat(conversation: List<ChatMessage>): ChatReply {
    val apiKey = apiKey() ?: throw LlmNotConfiguredException()

    val messages =
        listOfNotNull(
            configuration.systemPrompt
                ?.takeIf { it.isNotBlank() }
                ?.let { ChatMessage("system", it) }
        ) + conversation

    val body =
        objectMapper.writeValueAsBytes(
            ChatCompletionRequest(configuration.model, messages, stream = true)
        )

    val request =
        HttpRequest.newBuilder(URI.create("${configuration.baseUrl.trimEnd('/')}/chat/completions"))
            .timeout(requestTimeout)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build()

    val response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
    val responseBody = response.body()

    if (response.statusCode() != okStatus) {
      val text = responseBody.use { it.readNBytes(loggedBodyLength).decodeToString() }
      throw LlmFailedException("The API answered ${response.statusCode()}: $text")
    }

    val pieces =
        responseBody
            .bufferedReader()
            .lines()
            .map { it.trim() }
            // Other lines are blank separators, or comments to keep the connection open
            .filter { it.startsWith(dataPrefix) }
            .map { it.removePrefix(dataPrefix).trim() }
            .takeWhile { it != doneData }
            .map { pieceOf(it) }
            .filter { it.isNotEmpty() }

    return ChatReply(responseBody, pieces)
  }

  private fun pieceOf(data: String): String {
    val chunk =
        try {
          objectMapper.readValue(data, ChatCompletionChunk::class.java)
        } catch (exception: IOException) {
          throw LlmFailedException("The API sent an unreadable event", exception)
        }

    chunk?.error?.let { throw LlmFailedException("The API failed mid-answer: ${it.message}") }

    return chunk?.choices?.firstOrNull()?.delta?.content.orEmpty()
  }

  private fun apiKey(): String? {
    val fromFile = configuration.apiKeyFile?.let { Files.readString(Path.of(it)).trim() }

    return (fromFile ?: configuration.apiKey)?.takeIf { it.isNotBlank() }
  }
}
