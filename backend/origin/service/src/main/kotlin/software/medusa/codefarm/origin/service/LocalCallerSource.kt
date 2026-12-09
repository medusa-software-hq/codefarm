package software.medusa.codefarm.origin.service

import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import jakarta.inject.Singleton

/** The environment `task gradle:runService` runs the service in, on a developer's machine. */
const val localEnvironment = "local"

/** The one caller of a service running locally, where nobody signs in. */
val localCaller = Caller("local-developer", "developer@localhost")

/** Names the local developer as every request's caller. */
@Singleton
@Requires(env = [localEnvironment])
class LocalCallerSource : CallerSource {
  override fun callerOf(request: HttpRequest<*>): Caller = localCaller
}
