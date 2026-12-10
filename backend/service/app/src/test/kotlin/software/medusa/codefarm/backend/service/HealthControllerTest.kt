package software.medusa.codefarm.backend.service

import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HealthControllerTest {
  // IAP names no caller, as for the load balancer's checks and Kubernetes' probes
  private val service = TestService(IapCallerSource)

  @AfterAll fun stopService() = service.close()

  @Test
  fun `answers without a caller`() {
    assertEquals("ok", service.client.toBlocking().retrieve("/healthz"))
  }
}
