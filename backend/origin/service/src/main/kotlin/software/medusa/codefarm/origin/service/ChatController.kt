package software.medusa.codefarm.origin.service

import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.serde.ObjectMapper
import io.micronaut.serde.annotation.Serdeable
import org.slf4j.LoggerFactory
import reactor.core.publisher.Flux
import reactor.core.scheduler.Schedulers

@Serdeable data class ChatRequest(val messages: List<ChatMessage>)

/**
 * One line of a streamed answer: a piece of its text, its end, or why it broke off. A stream that
 * ends without [done] or [error] was cut off on the way.
 */
@Serdeable
data class ChatEvent(
    val delta: String? = null,
    val done: Boolean? = null,
    val error: String? = null,
)

@Serdeable data class ChatError(val error: String)

/** The roles a conversation may have; the system prompt is the service's own. */
private val conversationRoles = setOf("user", "assistant")

/** Keeps a conversation within what the model reads, and what the service holds in memory. */
private const val maxMessages = 500

private const val maxCharacters = 400_000

private val ndjson = MediaType("application/x-ndjson")

private val logger = LoggerFactory.getLogger(ChatController::class.java)

/** Continues a conversation with the configured model, streaming its answer as it's written. */
@Controller("/impl/api")
class ChatController(
    private val llmClient: LlmClient,
    private val objectMapper: ObjectMapper,
) {
  @Post("/chat")
  @ExecuteOn(TaskExecutors.BLOCKING)
  fun chat(@Body request: ChatRequest): HttpResponse<*> {
    val problem = problemWith(request.messages)
    if (problem != null) {
      return HttpResponse.badRequest(ChatError(problem))
    }

    val reply =
        try {
          llmClient.chat(request.messages)
        } catch (_: LlmNotConfiguredException) {
          return HttpResponse.status<ChatError>(HttpStatus.SERVICE_UNAVAILABLE)
              .body(ChatError("The service has no API key configured"))
        } catch (exception: LlmFailedException) {
          logger.warn("Asking the model failed", exception)
          return HttpResponse.status<ChatError>(HttpStatus.BAD_GATEWAY)
              .body(ChatError("Asking the model failed"))
        }

    val events =
        Flux.using(
                { reply },
                { Flux.fromStream(it.pieces).map { piece -> ChatEvent(delta = piece) } },
                { it.close() },
            )
            .concatWith(Flux.just(ChatEvent(done = true)))
            .onErrorResume { exception ->
              logger.warn("The model's answer broke off", exception)
              Flux.just(ChatEvent(error = "The model's answer broke off"))
            }
            // Reading the answer blocks until the model writes more
            .subscribeOn(Schedulers.boundedElastic())
            // One JSON object a line, written as soon as it's there
            .map { objectMapper.writeValueAsBytes(it) + '\n'.code.toByte() }

    return HttpResponse.ok(events).contentType(ndjson)
  }

  private fun problemWith(messages: List<ChatMessage>): String? =
      when {
        messages.isEmpty() -> "The conversation is empty"
        messages.size > maxMessages -> "The conversation is too long"
        messages.any { it.role !in conversationRoles } -> "A message has an unknown role"
        messages.any { it.content.isNullOrBlank() } -> "A message is empty"
        messages.last().role != "user" -> "The conversation doesn't end with the user's message"
        messages.sumOf { it.content.orEmpty().length } > maxCharacters ->
            "The conversation is too long"
        else -> null
      }
}
