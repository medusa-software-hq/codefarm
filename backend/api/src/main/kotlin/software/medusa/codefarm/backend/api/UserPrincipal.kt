package software.medusa.codefarm.backend.api

import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.auth.principal
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.withContext
import software.medusa.codefarm.backend.core.userEmailKey

/** The person who made a request, as the [AuthenticationMode] vouches for them. */
data class UserPrincipal(val email: String)

/** Who made this request; there's one on every route that needs authentication. */
val ApplicationCall.userPrincipal: UserPrincipal
  get() = checkNotNull(principal<UserPrincipal>()) { "This route doesn't need authentication." }

/** Names each request's user in the logs written while handling it, once they're authenticated. */
val UserLogContext =
    createRouteScopedPlugin("UserLogContext") {
      checkNotNull(route) { "Only authenticated routes know the user." }
          .intercept(ApplicationCallPipeline.Call) {
            withContext(MDCContext(mapOf(userEmailKey to context.userPrincipal.email))) {
              proceed()
            }
          }
    }
