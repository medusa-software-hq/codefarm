package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.exceptions.HttpClientResponseException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenApiTest {
  private val service = TestService(IapCallerSource)

  @AfterAll fun stopService() = service.close()

  private val apiRoot = "http://localhost:${service.apiPort}/impl/api/"

  private fun <T : Any> MutableHttpRequest<T>.signedIn(id: String): MutableHttpRequest<T> =
      header(iapUserIdHeader, "accounts.google.com:$id")
          .header(iapUserEmailHeader, "accounts.google.com:$id@example.com")

  private fun get(request: MutableHttpRequest<Any>): String =
      service.apiClient.toBlocking().retrieve(request, String::class.java)

  @Test
  fun `the root names the document, as the caller reached it, without a key`() {
    assertEquals("""{"openapi_url":"${apiRoot}openapi.yaml"}""", get(HttpRequest.GET("/impl/api/")))
  }

  @Test
  fun `behind the Gateway, the root names the document at the host it was called at`() {
    val request =
        HttpRequest.GET<Any>("/impl/api/")
            .header("Host", "api.example.com")
            .header("X-Forwarded-Proto", "https")

    // The test service's API root is the port's own path, as it's called directly
    assertEquals(
        """{"openapi_url":"https://api.example.com/impl/api/openapi.yaml"}""",
        get(request),
    )
  }

  @Test
  fun `serves the document, its server the API's root`() {
    val document = get(HttpRequest.GET("/impl/api/openapi.yaml"))

    assertContains(document, "openapi: 3.0.3")
    assertContains(document, "servers:\n  - url: ${apiRoot.removeSuffix("/")}\n")
  }

  @Test
  fun `the rest of the API still takes a key`() {
    val refusal =
        assertFailsWith<HttpClientResponseException> { get(HttpRequest.GET("/impl/api/cycles")) }
    assertEquals(HttpStatus.UNAUTHORIZED, refusal.status)
  }

  @Test
  fun `the root and the document are only at the API's port`() {
    val refusal =
        assertFailsWith<HttpClientResponseException> {
          service.client
              .toBlocking()
              .retrieve(HttpRequest.GET<Any>("/impl/api/").signedIn("alice"), String::class.java)
        }
    assertEquals(HttpStatus.NOT_FOUND, refusal.status)
  }

  @Test
  fun `answers as the document says, with states by their names in it, and every field`() {
    val client = service.client.toBlocking()
    val cycles =
        client.retrieve(
            HttpRequest.GET<Any>("/impl/api/cycles").signedIn("bob"),
            String::class.java,
        )

    assertContains(cycles, """"state":"editing"""")

    val cycleId = Regex(""""id":"([^"]+)"""").find(cycles)!!.groupValues[1]
    val cycle =
        client.retrieve(
            HttpRequest.GET<Any>("/impl/api/cycles/$cycleId").signedIn("bob"),
            String::class.java,
        )
    assertContains(cycle, """"tasks":[]""")
  }

  @Test
  fun `refuses as the document says`() {
    val refusal =
        assertFailsWith<HttpClientResponseException> {
          service.client
              .toBlocking()
              .retrieve(
                  HttpRequest.POST("/impl/api/repositories", mapOf("name" to "not a name"))
                      .signedIn("carol"),
                  String::class.java,
              )
        }
    assertEquals(HttpStatus.BAD_REQUEST, refusal.status)
    assertEquals(
        """{"error":"Name the repository as owner/name"}""",
        refusal.response.getBody(String::class.java).get(),
    )
  }
}
