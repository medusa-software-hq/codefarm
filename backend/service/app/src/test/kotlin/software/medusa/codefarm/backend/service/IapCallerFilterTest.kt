package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class IapCallerFilterTest {
  private val service = TestService(IapCallerSource)

  private val client
    get() = service.client

  @AfterAll fun stopService() = service.close()

  @Test
  fun `lets through the caller IAP names`() {
    val request =
        HttpRequest.GET<Any>("/impl/api/cycles")
            .header(iapUserIdHeader, "accounts.google.com:42")
            .header(iapUserEmailHeader, "accounts.google.com:person@example.com")

    val response = client.toBlocking().exchange(request, String::class.java)

    assertEquals(HttpStatus.OK, response.status)
    assertContains(response.body().orEmpty(), "\"state\":\"editing\"")
  }

  @Test
  fun `refuses a request IAP names no caller for`() {
    val error =
        assertFailsWith<HttpClientResponseException> {
          client.toBlocking().retrieve("/impl/api/cycles")
        }

    assertEquals(HttpStatus.FORBIDDEN, error.status)
  }

  @Test
  fun `refuses a request that names only an email`() {
    val request =
        HttpRequest.GET<Any>("/impl/api/cycles")
            .header(iapUserEmailHeader, "accounts.google.com:person@example.com")

    val error =
        assertFailsWith<HttpClientResponseException> {
          client.toBlocking().exchange(request, String::class.java)
        }

    assertEquals(HttpStatus.FORBIDDEN, error.status)
  }
}
