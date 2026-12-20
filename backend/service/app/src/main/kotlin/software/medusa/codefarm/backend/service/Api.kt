package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Produces
import io.micronaut.http.context.ServerRequestContext
import io.micronaut.http.server.exceptions.ExceptionHandler
import jakarta.inject.Singleton
import software.medusa.codefarm.backend.service.api.models.ApiError
import software.medusa.codefarm.backend.service.api.models.Created
import software.medusa.codefarm.backend.storage.CycleResult

/** Keeps a description or feedback within what the model reads. */
private const val maxTextLength = 100_000

/** What's wrong with a text the person wrote, if anything. */
internal fun problemWith(text: String): String? =
    when {
      text.isBlank() -> "The text is empty"
      text.length > maxTextLength -> "The text is too long"
      else -> null
    }

/**
 * A request the API refuses, answered with [status] and [reason] as an [ApiError]. The generated
 * controllers' methods answer with their success's type alone, so refusals are thrown.
 */
class ApiRefusal(val status: HttpStatus, val reason: String) : RuntimeException(reason)

internal fun badRequest(reason: String) = ApiRefusal(HttpStatus.BAD_REQUEST, reason)

internal fun conflict(reason: String) = ApiRefusal(HttpStatus.CONFLICT, reason)

internal fun notFound(reason: String) = ApiRefusal(HttpStatus.NOT_FOUND, reason)

internal fun taskNotFound() = notFound("There's no such task")

/** Answers an [ApiRefusal] with its status and reason. */
@Produces
@Singleton
class ApiRefusalHandler : ExceptionHandler<ApiRefusal, HttpResponse<ApiError>> {
  override fun handle(request: HttpRequest<*>, exception: ApiRefusal): HttpResponse<ApiError> =
      HttpResponse.status<ApiError>(exception.status).body(ApiError(exception.reason))
}

/** The request being handled; the generated controllers' methods aren't given it. */
internal fun currentRequest(): HttpRequest<Any> =
    ServerRequestContext.currentRequest<Any>().orElseThrow {
      IllegalStateException("There's no request being handled")
    }

/** Whose tasks a request is about: its caller's, as IAP or their API key names them. */
internal val HttpRequest<*>.owner: String
  get() = checkNotNull(caller) { "CallerFilter lets no request through without a caller" }.subject

/** Whose tasks the request being handled is about. */
internal fun currentOwner(): String = currentRequest().owner

/** What was wrong with a change of a cycle or its graph, saying of a missing one [notFound]. */
private fun refusalOf(result: CycleResult, notFound: String): ApiRefusal? =
    when (result) {
      is CycleResult.Done -> null
      CycleResult.NotFound -> notFound(notFound)
      is CycleResult.WrongState -> conflict(result.reason)
      is CycleResult.Invalid -> badRequest(result.reason)
    }

/** The answer to a request that made a cycle or task: its ID. */
internal fun createdBy(result: CycleResult, notFound: String): HttpResponse<Created> {
  refusalOf(result, notFound)?.let { throw it }
  val id = checkNotNull((result as CycleResult.Done).id) { "A cycle or task made has an ID" }
  return HttpResponse.ok(Created(id))
}

/** The answer to a request that changed a cycle or its graph. */
internal fun doneBy(result: CycleResult, notFound: String): HttpResponse<Unit> {
  refusalOf(result, notFound)?.let { throw it }
  return HttpResponse.noContent()
}
