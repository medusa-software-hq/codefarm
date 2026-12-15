package software.medusa.codefarm.backend.api

import io.micronaut.http.HttpRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ApiTest {
  private val api = TestApi()

  @AfterAll fun stopService() = api.close()

  @Test
  fun `answers health checks`() {
    assertEquals("ok", api.client.toBlocking().retrieve("/healthz"))
  }

  @Test
  fun `greets`() {
    val request = HttpRequest.POST("/api/sayHello", SayHelloRequest(name = "Jakub"))
    val response = api.client.toBlocking().retrieve(request, SayHelloResponse::class.java)
    assertEquals(SayHelloResponse(message = "Hello, Jakub, from Codefarm gen2"), response)
  }
}
