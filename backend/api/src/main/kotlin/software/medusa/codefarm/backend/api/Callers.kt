package software.medusa.codefarm.backend.api

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.request.header
import io.ktor.util.AttributeKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import software.medusa.codefarm.backend.core.PersonId
import software.medusa.codefarm.backend.service.PersonService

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

private val callerKey = AttributeKey<PersonId>("caller")

/** Who made the request, as [Authentication] told it; null if it refused the request. */
val ApplicationCall.caller: PersonId?
  get() = attributes.getOrNull(callerKey)

class AuthenticationConfig {
  lateinit var callers: CallerSource
  lateinit var persons: PersonService
}

/**
 * The API layer authenticates, the service authorizes: a request whose caller can't be told is
 * refused before any method runs, and the rest name a person.
 */
val Authentication =
    createRouteScopedPlugin("Authentication", ::AuthenticationConfig) {
      val callers = pluginConfig.callers
      val persons = pluginConfig.persons
      onCall { call ->
        val email = callers.emailOf(call)
        if (email == null) {
          call.respondError(HttpStatusCode.Unauthorized, "unauthenticated", "Nobody signed in.")
        } else {
          call.attributes.put(callerKey, withContext(Dispatchers.IO) { persons.personOf(email) })
        }
      }
    }
