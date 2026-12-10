package software.medusa.codefarm.origin.service

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import io.micronaut.test.support.TestPropertyProvider
import jakarta.inject.Inject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import org.junit.jupiter.api.TestInstance

/** The service as it runs in the cluster: without a worker in its process, nor one to reach. */
@MicronautTest(environments = [localEnvironment])
@Property(name = roleProperty, value = serviceRole)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ServiceRoleTest : TestPropertyProvider {
  @Inject @field:Client("/") lateinit var client: HttpClient

  override fun getProperties() = mapOf("codefarm.database.url" to TestDatabase.create())

  @Inject lateinit var workerWaker: WorkerWaker

  @Test
  fun `wakes the worker over HTTP`() {
    assertIs<HttpWorkerWaker>(workerWaker)
  }

  @Test
  fun `queues a conversation for a worker elsewhere`() {
    val response =
        client
            .toBlocking()
            .exchange(
                HttpRequest.POST("/impl/api/conversations", mapOf("content" to "2 + 2?")),
                Created::class.java,
            )
    assertEquals(HttpStatus.CREATED, response.status)

    val conversation =
        client
            .toBlocking()
            .retrieve(
                "/impl/api/conversations/${assertNotNull(response.body()).id}",
                ConversationView::class.java,
            )
    assertEquals("queued", conversation.job?.state)
  }
}
