package software.medusa.codefarm.backend.service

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
  fun `greets`() {
    val hello = service.client.toBlocking().retrieve("/impl/api/hello", Hello::class.java)
    assertEquals(Hello(message = "Hello from Codefarm gen2"), hello)
  }
}
