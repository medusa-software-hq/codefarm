package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus

/** Who calls: who signed in, as IAP vouches for, or who made the API key a program sends. */
data class Caller(val subject: String, val email: String)

/** The request attribute `CallerFilter` puts the caller under. */
private const val callerAttribute = "codefarm.caller"

/** The caller, once `CallerFilter` has let the request through. */
val HttpRequest<*>.caller: Caller?
  get() = getAttribute(callerAttribute, Caller::class.java).orElse(null)

fun HttpRequest<*>.setCaller(caller: Caller) {
  setAttribute(callerAttribute, caller)
}

/** Tells who the caller of a request is, or that it can't tell. */
fun interface CallerSource {
  fun callerOf(request: HttpRequest<*>): Caller?

  /** The answer to a request whose caller it can't tell. */
  fun refusal(): HttpResponse<*> = HttpResponse.status<Any>(HttpStatus.FORBIDDEN)
}
