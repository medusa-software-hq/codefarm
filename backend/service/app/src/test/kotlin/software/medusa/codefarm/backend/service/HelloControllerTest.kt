package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HelloControllerTest {
  private val service = TestService(FixedCallerSource(localCaller))

  private val client
    get() = service.client

  @AfterAll fun stopService() = service.close()

  @Test
  fun `greets the caller`() {
    val response =
        client.toBlocking().exchange(HttpRequest.GET<Any>("/impl/api/hello"), String::class.java)

    assertEquals("Hi, developer@localhost, from Codefarm's origin", response.body())
    assertEquals(MediaType.TEXT_PLAIN_TYPE, response.contentType.orElse(null))
  }
}
