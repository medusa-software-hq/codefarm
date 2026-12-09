package software.medusa.codefarm.origin.service

import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.serde.annotation.Serdeable
import org.slf4j.LoggerFactory

@Serdeable data class AskRequest(val question: String)

@Serdeable data class AskResponse(val answer: String)

@Serdeable data class AskError(val error: String)

private val logger = LoggerFactory.getLogger(AskController::class.java)

/** Answers a single question with the configured model: a proof that asking it works. */
@Controller("/impl/api")
class AskController(private val llmClient: LlmClient) {
  @Post("/ask")
  @ExecuteOn(TaskExecutors.BLOCKING)
  fun ask(@Body request: AskRequest): HttpResponse<*> {
    if (request.question.isBlank()) {
      return HttpResponse.badRequest(AskError("The question is empty"))
    }

    return try {
      HttpResponse.ok(AskResponse(llmClient.ask(request.question)))
    } catch (_: LlmNotConfiguredException) {
      HttpResponse.status<AskError>(HttpStatus.SERVICE_UNAVAILABLE)
          .body(AskError("The service has no API key configured"))
    } catch (exception: LlmFailedException) {
      logger.warn("Asking the model failed", exception)
      HttpResponse.status<AskError>(HttpStatus.BAD_GATEWAY)
          .body(AskError("Asking the model failed"))
    }
  }
}
