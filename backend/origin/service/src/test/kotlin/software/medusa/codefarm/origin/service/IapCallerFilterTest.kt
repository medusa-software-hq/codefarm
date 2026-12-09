package software.medusa.codefarm.origin.service

import io.micronaut.context.annotation.Property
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

@MicronautTest
// Answers no conversations, so it needs no database
@Property(name = roleProperty, value = serviceRole)
class IapCallerFilterTest {
  @Inject @field:Client("/") lateinit var client: HttpClient

  @Test
  fun `greets the caller IAP names`() {
    val request =
        HttpRequest.GET<Any>("/impl/api/hello")
            .header(iapUserIdHeader, "accounts.google.com:42")
            .header(iapUserEmailHeader, "accounts.google.com:person@example.com")

    val response = client.toBlocking().exchange(request, String::class.java)

    assertEquals("Hi, person@example.com, from Codefarm's origin", response.body())
  }

  @Test
  fun `refuses a request IAP names no caller for`() {
    val error =
        assertFailsWith<HttpClientResponseException> {
          client.toBlocking().retrieve("/impl/api/hello")
        }

    assertEquals(HttpStatus.FORBIDDEN, error.status)
  }

  @Test
  fun `refuses a request that names only an email`() {
    val request =
        HttpRequest.GET<Any>("/impl/api/hello")
            .header(iapUserEmailHeader, "accounts.google.com:person@example.com")

    val error =
        assertFailsWith<HttpClientResponseException> {
          client.toBlocking().exchange(request, String::class.java)
        }

    assertEquals(HttpStatus.FORBIDDEN, error.status)
  }
}
