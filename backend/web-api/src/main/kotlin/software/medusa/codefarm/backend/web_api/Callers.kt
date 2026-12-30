package software.medusa.codefarm.backend.web_api

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.request.header

/** Tells who made a request, by email, or that nobody can be told. */
fun interface CallerSource {
  fun emailOf(call: ApplicationCall): String?
}

/** The header IAP names who it let through with, as `accounts.google.com:<email>`. */
const val iapEmailHeader = "X-Goog-Authenticated-User-Email"

/**
 * Takes the caller from the header IAP adds to each request it lets through. That's only as
 * trustworthy as IAP being on for the service's backend: without it, anyone could set it.
 */
val iapCallerSource = CallerSource { call ->
  call.request.header(iapEmailHeader)?.substringAfter(':')?.takeIf { it.isNotBlank() }
}

/** Names one fixed caller, for local development, where there is no IAP. */
fun fixedCallerSource(email: String) = CallerSource { email }

class AuthenticationConfig {
  lateinit var callers: CallerSource
}

/** Refuses a request whose caller can't be told, before any method runs. */
val Authentication =
    createRouteScopedPlugin("Authentication", ::AuthenticationConfig) {
      val callers = pluginConfig.callers
      onCall { call ->
        if (callers.emailOf(call) == null) {
          call.respondError(HttpStatusCode.Unauthorized, "unauthenticated", "Nobody signed in.")
        }
      }
    }
