package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import software.medusa.codefarm.backend.service.api.models.ApiError
import software.medusa.codefarm.backend.storage.ApiKeyStore

private const val bearerPrefix = "Bearer "

/**
 * Takes the caller from the API key a program sends, as `Authorization: Bearer cf_…`: the person
 * who made the key. Reads no header IAP sets, as nothing strips those before the API's port.
 */
class ApiKeyCallerSource(private val store: ApiKeyStore) : CallerSource {
  override fun callerOf(request: HttpRequest<*>): Caller? {
    val authorization = request.headers.get(HttpHeaders.AUTHORIZATION) ?: return null
    if (!authorization.startsWith(bearerPrefix, ignoreCase = true)) return null
    val owner = store.ownerOf(authorization.substring(bearerPrefix.length).trim()) ?: return null
    return Caller(owner.subject, owner.email)
  }

  override fun refusal(): HttpResponse<*> =
      HttpResponse.status<ApiError>(HttpStatus.UNAUTHORIZED)
          .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
          .body(ApiError("Send a Codefarm API key, as Authorization: Bearer cf_…"))
}
