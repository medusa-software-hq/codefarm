package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpRequest

/** The one caller of a service running on a developer's machine, where nobody signs in. */
val localCaller = Caller("local-developer", "developer@localhost")

/** Names the same caller for every request, as the local stack does, without IAP before it. */
class FixedCallerSource(private val caller: Caller) : CallerSource {
  override fun callerOf(request: HttpRequest<*>): Caller = caller
}
