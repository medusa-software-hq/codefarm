package software.medusa.codefarm.origin.service

import io.micronaut.serde.ObjectMapper
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

@Serdeable data class ChatMessage(val role: String, val content: String?)

@Serdeable data class ChatCompletionRequest(val model: String, val messages: List<ChatMessage>)

@Serdeable data class ChatCompletionChoice(val message: ChatMessage)

@Serdeable data class ChatCompletionResponse(val choices: List<ChatCompletionChoice>)

/** The service has no API key to ask with. */
class LlmNotConfiguredException : RuntimeException("No API key is configured")

/** The API didn't answer as expected. */
class LlmFailedException(message: String) : RuntimeException(message)

private const val okStatus = 200

/** How much of a failed answer's body to log. */
private const val loggedBodyLength = 500

/** Models can take a while to think. */
private val requestTimeout = Duration.ofMinutes(2)

/** Asks the configured model questions through its chat completions API. */
@Singleton
class LlmClient(
    private val configuration: LlmConfiguration,
    private val objectMapper: ObjectMapper,
) {
  private val httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

  /** Answers a single question, with no conversation before it. */
  fun ask(question: String): String {
    val apiKey = apiKey() ?: throw LlmNotConfiguredException()

    val body =
        objectMapper.writeValueAsBytes(
            ChatCompletionRequest(configuration.model, listOf(ChatMessage("user", question)))
        )

    val request =
        HttpRequest.newBuilder(URI.create("${configuration.baseUrl.trimEnd('/')}/chat/completions"))
            .timeout(requestTimeout)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build()

    val response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray())

    if (response.statusCode() != okStatus) {
      throw LlmFailedException(
          "The API answered ${response.statusCode()}: ${response.body().decodeToString().take(loggedBodyLength)}"
      )
    }

    val completion = objectMapper.readValue(response.body(), ChatCompletionResponse::class.java)

    return completion?.choices?.firstOrNull()?.message?.content
        ?: throw LlmFailedException("The API's answer had no content")
  }

  private fun apiKey(): String? {
    val fromFile = configuration.apiKeyFile?.let { Files.readString(Path.of(it)).trim() }

    return (fromFile ?: configuration.apiKey)?.takeIf { it.isNotBlank() }
  }
}
