package software.medusa.codefarm.backend.gcpsupport

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Reads the latest versions of a project's Secret Manager secrets, as the pod's Workload Identity,
 * from the metadata server's token; no client library, for a few requests made once, at startup.
 */
class GoogleSecrets(private val projectId: String) {
  private val http = HttpClient.newHttpClient()

  private val token by lazy {
    val request =
        HttpRequest.newBuilder(URI.create(tokenUrl)).header("Metadata-Flavor", "Google").build()
    field(get(request), "access_token")
  }

  /** The latest version of the secret named [id]. */
  fun read(id: String): String {
    val url =
        "https://secretmanager.googleapis.com/v1/projects/$projectId/secrets/$id/versions/latest:access"
    val request =
        HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer $token").build()
    val payload = Json.parseToJsonElement(get(request)).jsonObject.getValue("payload")
    val data = payload.jsonObject.getValue("data").jsonPrimitive.content
    return Base64.getDecoder().decode(data).decodeToString().trim()
  }

  private fun get(request: HttpRequest): String {
    val response = http.send(request, HttpResponse.BodyHandlers.ofString())
    check(response.statusCode() == okStatus) {
      "${request.uri()} answered ${response.statusCode()}: ${response.body()}"
    }
    return response.body()
  }

  private fun field(body: String, name: String): String =
      Json.parseToJsonElement(body).jsonObject.getValue(name).jsonPrimitive.content

  private companion object {
    const val okStatus = 200
    const val tokenUrl =
        "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token"
  }
}
