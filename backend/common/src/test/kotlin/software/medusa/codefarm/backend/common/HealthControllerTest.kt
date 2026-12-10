package software.medusa.codefarm.backend.common

import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import kotlin.test.Test
import kotlin.test.assertEquals

@MicronautTest
class HealthControllerTest {
  @Inject @field:Client("/") lateinit var client: HttpClient

  @Test
  fun `answers without a caller`() {
    assertEquals("ok", client.toBlocking().retrieve("/healthz"))
  }
}
