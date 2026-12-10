package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID

@Serdeable data class Created(val id: UUID)

@Serdeable data class ApiError(val error: String)

/** Keeps a description or feedback within what the model reads. */
private const val maxTextLength = 100_000

/** What's wrong with a text the person wrote, if anything. */
internal fun problemWith(text: String): String? =
    when {
      text.isBlank() -> "The text is empty"
      text.length > maxTextLength -> "The text is too long"
      else -> null
    }

internal fun badRequest(reason: String): HttpResponse<*> = HttpResponse.badRequest(ApiError(reason))

internal fun conflict(reason: String): HttpResponse<*> =
    HttpResponse.status<ApiError>(HttpStatus.CONFLICT).body(ApiError(reason))

internal fun taskNotFound(): HttpResponse<*> =
    HttpResponse.notFound(ApiError("There's no such task"))

/** Whose tasks a request is about: its caller's, as IAP names them. */
internal val HttpRequest<*>.owner: String
  get() = checkNotNull(caller) { "CallerFilter lets no request through without a caller" }.subject
