package software.medusa.codefarm.backend.service

import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.exceptions.HttpClientResponseException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import software.medusa.codefarm.backend.storage.ApiKeyView
import software.medusa.codefarm.backend.storage.NewApiKey

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ApiKeysTest {
  private val service = TestService(IapCallerSource)

  @AfterAll fun stopService() = service.close()

  /** A request through IAP, as it names the person [id]. */
  private fun <T : Any> MutableHttpRequest<T>.signedIn(id: String): MutableHttpRequest<T> =
      header(iapUserIdHeader, "accounts.google.com:$id")
          .header(iapUserEmailHeader, "accounts.google.com:$id@example.com")

  private fun makeKey(person: String, name: String = "script"): NewApiKey =
      service.client
          .toBlocking()
          .retrieve(
              HttpRequest.POST("/impl/api/api-keys", mapOf("name" to name)).signedIn(person),
              NewApiKey::class.java,
          )

  private fun keysOf(person: String): List<ApiKeyView> =
      service.client
          .toBlocking()
          .retrieve(
              HttpRequest.GET<Any>("/impl/api/api-keys").signedIn(person),
              Argument.listOf(ApiKeyView::class.java),
          )

  private fun callWithKey(key: String, path: String = "/impl/api/cycles") =
      service.apiClient
          .toBlocking()
          .exchange(HttpRequest.GET<Any>(path).bearerAuth(key), String::class.java)

  private fun refusal(block: () -> Unit): HttpStatus =
      assertFailsWith<HttpClientResponseException> { block() }.status

  @Test
  fun `a key acts as the person who made it`() {
    val key = makeKey("alice").key

    // Alice's cycle, as she sees it through IAP, is the one her key sees
    val throughIap =
        service.client
            .toBlocking()
            .retrieve(HttpRequest.GET<Any>("/impl/api/cycles").signedIn("alice"))
    val response = callWithKey(key)

    assertEquals(HttpStatus.OK, response.status)
    assertEquals(throughIap, response.body())
  }

  @Test
  fun `the key is shown once and listed by its prefix`() {
    val made = makeKey("bob", "deploy bot")

    assertTrue(made.key.startsWith("cf_"))
    val listed = keysOf("bob").single { it.id == made.id }
    assertEquals("deploy bot", listed.name)
    assertTrue(made.key.startsWith(listed.prefix))
    assertTrue(listed.prefix.length < made.key.length)
  }

  @Test
  fun `a revoked key is refused`() {
    val made = makeKey("carol")
    callWithKey(made.key)

    service.client
        .toBlocking()
        .exchange<Any, Any>(
            HttpRequest.DELETE<Any>("/impl/api/api-keys/${made.id}").signedIn("carol")
        )

    assertEquals(HttpStatus.UNAUTHORIZED, refusal { callWithKey(made.key) })
    assertFalse(keysOf("carol").any { it.id == made.id })
  }

  @Test
  fun `nobody else sees or revokes a person's key`() {
    val made = makeKey("dave")

    assertFalse(keysOf("eve").any { it.id == made.id })
    assertEquals(
        HttpStatus.NOT_FOUND,
        refusal {
          service.client
              .toBlocking()
              .exchange<Any, Any>(
                  HttpRequest.DELETE<Any>("/impl/api/api-keys/${made.id}").signedIn("eve")
              )
        },
    )
    assertEquals(HttpStatus.OK, callWithKey(made.key).status)
  }

  @Test
  fun `the API's port refuses a request without a key, or with a wrong one`() {
    val missing =
        assertFailsWith<HttpClientResponseException> {
          service.apiClient.toBlocking().exchange("/impl/api/cycles", String::class.java)
        }
    assertEquals(HttpStatus.UNAUTHORIZED, missing.status)
    assertEquals("Bearer", missing.response.headers.get("WWW-Authenticate"))

    assertEquals(HttpStatus.UNAUTHORIZED, refusal { callWithKey("cf_not-a-key") })
    assertEquals(HttpStatus.UNAUTHORIZED, refusal { callWithKey("something else") })
  }

  @Test
  fun `the API's port ignores the headers IAP sets`() {
    val status = refusal {
      service.apiClient
          .toBlocking()
          .exchange(HttpRequest.GET<Any>("/impl/api/cycles").signedIn("alice"), String::class.java)
    }

    assertEquals(HttpStatus.UNAUTHORIZED, status)
  }

  @Test
  fun `a key can't make or list keys`() {
    val key = makeKey("frank").key

    assertEquals(HttpStatus.NOT_FOUND, refusal { callWithKey(key, "/impl/api/api-keys") })
    assertEquals(
        HttpStatus.NOT_FOUND,
        refusal {
          service.apiClient
              .toBlocking()
              .exchange(
                  HttpRequest.POST("/impl/api/api-keys", mapOf("name" to "more")).bearerAuth(key),
                  String::class.java,
              )
        },
    )
  }

  @Test
  fun `the frontend's port takes no keys`() {
    val key = makeKey("grace").key

    val status = refusal {
      service.client
          .toBlocking()
          .exchange(HttpRequest.GET<Any>("/impl/api/cycles").bearerAuth(key), String::class.java)
    }

    assertEquals(HttpStatus.FORBIDDEN, status)
  }

  @Test
  fun `a key needs a name`() {
    val error = assertFailsWith<HttpClientResponseException> { makeKey("heidi", name = "  ") }

    assertEquals(HttpStatus.BAD_REQUEST, error.status)
    assertNotNull(error.response.getBody(String::class.java).orElse(null)).let {
      assertContains(it, "Name the key")
    }
  }
}
