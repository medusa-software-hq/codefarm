package software.medusa.codefarm.origin.service

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

@MicronautTest
class IapCallerFilterTest {
  @Inject @field:Client("/") lateinit var client: HttpClient

  @Inject lateinit var callerSource: CallerSource

  @Test
  fun `trusts IAP's token outside local development`() {
    assertIs<IapCallerSource>(callerSource)
  }

  @Test
  fun `refuses a request that only names a caller in IAP's plain headers`() {
    val request =
        HttpRequest.GET<Any>("/impl/api/hello")
            .header("x-goog-authenticated-user-id", "accounts.google.com:42")
            .header("x-goog-authenticated-user-email", "accounts.google.com:person@example.com")

    val error =
        assertFailsWith<HttpClientResponseException> {
          client.toBlocking().exchange(request, String::class.java)
        }

    assertEquals(HttpStatus.FORBIDDEN, error.status)
  }

  @Test
  fun `refuses a request without IAP's token`() {
    val error =
        assertFailsWith<HttpClientResponseException> {
          client.toBlocking().retrieve("/impl/api/hello")
        }

    assertEquals(HttpStatus.FORBIDDEN, error.status)
  }
}
