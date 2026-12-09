package software.medusa.codefarm.origin.service

import io.micronaut.http.HttpRequest

/** Who signed in, as what stands in front of the service vouches for. */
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
}
