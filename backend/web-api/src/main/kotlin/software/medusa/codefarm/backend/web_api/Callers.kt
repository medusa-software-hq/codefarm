package software.medusa.codefarm.backend.web_api

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.request.header
import io.ktor.util.AttributeKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import software.medusa.codefarm.backend.core.PersonId
import software.medusa.codefarm.backend.domain_logic.ApiKeyService
import software.medusa.codefarm.backend.domain_logic.PersonService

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
  lateinit var apiKeys: ApiKeyService
}

/**
 * The API key a program sent, as `Authorization: Bearer <key>`; through IAP, its own token goes in
 * `Proxy-Authorization`.
 */
private fun ApplicationCall.apiKey(): String? =
    request
        .header(HttpHeaders.Authorization)
        ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
        ?.substring("Bearer ".length)
        ?.trim()
        ?.takeIf { it.startsWith("cf_") }

/**
 * The API layer authenticates, the service authorizes: a request whose caller can't be told is
 * refused before any method runs, and the rest name a person. A program names one with its API key,
 * and a person in the browser through IAP.
 */
val Authentication =
    createRouteScopedPlugin("Authentication", ::AuthenticationConfig) {
      val callers = pluginConfig.callers
      val persons = pluginConfig.persons
      val apiKeys = pluginConfig.apiKeys
      onCall { call ->
        val key = call.apiKey()
        if (key != null) {
          val person = withContext(Dispatchers.IO) { apiKeys.personOfKey(key) }
          if (person == null) {
            call.respondError(
                HttpStatusCode.Unauthorized,
                "invalid_api_key",
                "The API key is wrong, or was revoked.",
            )
          } else {
            call.attributes.put(callerKey, person)
          }
          return@onCall
        }
        val email = callers.emailOf(call)
        if (email == null) {
          call.respondError(HttpStatusCode.Unauthorized, "unauthenticated", "Nobody signed in.")
        } else {
          call.attributes.put(callerKey, withContext(Dispatchers.IO) { persons.personOf(email) })
        }
      }
    }
