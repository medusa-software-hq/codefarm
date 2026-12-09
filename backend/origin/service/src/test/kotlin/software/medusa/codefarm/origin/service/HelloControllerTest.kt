package software.medusa.codefarm.origin.service

import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import kotlin.test.Test
import kotlin.test.assertEquals

@MicronautTest(environments = [localEnvironment])
class HelloControllerTest {
  @Inject @field:Client("/") lateinit var client: HttpClient

  @Test
  fun `greets the caller`() {
    val response =
        client.toBlocking().exchange(HttpRequest.GET<Any>("/impl/api/hello"), String::class.java)

    assertEquals("Hello, developer@localhost, from Codefarm's origin", response.body())
    assertEquals(MediaType.TEXT_PLAIN_TYPE, response.contentType.orElse(null))
  }
}
