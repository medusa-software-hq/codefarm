package software.medusa.codefarm.origin.service

import io.micronaut.context.annotation.Property
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import kotlin.test.Test
import kotlin.test.assertEquals

@MicronautTest
// Answers no conversations, so it needs no database
@Property(name = roleProperty, value = serviceRole)
class HealthControllerTest {
  @Inject @field:Client("/") lateinit var client: HttpClient

  @Test
  fun `answers without a caller`() {
    assertEquals("ok", client.toBlocking().retrieve("/healthz"))
  }
}
