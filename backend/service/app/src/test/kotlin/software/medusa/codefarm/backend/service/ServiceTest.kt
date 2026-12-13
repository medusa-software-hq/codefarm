package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ServiceTest {
  private val service = TestService()

  @AfterAll fun stopService() = service.close()

  @Test
  fun `answers health checks`() {
    assertEquals("ok", service.client.toBlocking().retrieve("/healthz"))
  }

  @Test
  fun `greets by QUERY`() {
    val request =
        HttpRequest.create<SayHelloRequest>(HttpMethod.QUERY, "/api/sayHello")
            .body(SayHelloRequest(name = "Jakub"))
    val response = service.client.toBlocking().retrieve(request, SayHelloResponse::class.java)
    assertEquals(SayHelloResponse(message = "Hello, Jakub, from Codefarm gen2"), response)
  }
}
