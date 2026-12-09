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
import kotlin.test.assertIs

@MicronautTest
@Property(name = callerSourceProperty, value = "iap")
@Property(name = "codefarm.iap.project-number", value = "123")
class IapCallerFilterTest {
  @Inject @field:Client("/") lateinit var client: HttpClient

  @Inject lateinit var callerSource: CallerSource

  @Test
  fun `trusts IAP's token, not the edge's headers`() {
    assertIs<IapCallerSource>(callerSource)
  }

  @Test
  fun `refuses a request that only names a caller in the edge's headers`() {
    val request =
        HttpRequest.GET<Any>("/impl/api/hello")
            .header(callerSubjectHeader, "person")
            .header(callerEmailHeader, "person@example.com")

    val error =
        assertFailsWith<HttpClientResponseException> {
          client.toBlocking().exchange(request, String::class.java)
        }

    assertEquals(HttpStatus.FORBIDDEN, error.status)
  }
}
