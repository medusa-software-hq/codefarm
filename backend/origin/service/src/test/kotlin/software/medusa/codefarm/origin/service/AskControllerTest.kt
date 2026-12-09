package software.medusa.codefarm.origin.service

import com.sun.net.httpserver.HttpServer
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import io.micronaut.test.support.TestPropertyProvider
import jakarta.inject.Inject
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** Stands in for the model's API, answering with a canned completion. */
private class FakeLlm : AutoCloseable {
  val requests = mutableListOf<Pair<String?, String>>()

  var status = 200

  private val server =
      HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
        createContext("/v1/chat/completions") { exchange ->
          requests +=
              exchange.requestHeaders.getFirst("Authorization") to
                  exchange.requestBody.readAllBytes().decodeToString()

          val body =
              """{"id":"x","choices":[{"index":0,"message":{"role":"assistant","content":"Four"}}]}"""
                  .toByteArray()

          exchange.sendResponseHeaders(status, body.size.toLong())
          exchange.responseBody.use { it.write(body) }
        }
        start()
      }

  val baseUrl = "http://localhost:${server.address.port}/v1"

  override fun close() = server.stop(0)
}

@MicronautTest(environments = [localEnvironment])
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AskControllerTest : TestPropertyProvider {
  private val llm = FakeLlm()

  @Inject @field:Client("/") lateinit var client: HttpClient

  override fun getProperties() =
      mapOf(
          "codefarm.llm.base-url" to llm.baseUrl,
          "codefarm.llm.model" to "test/model",
          "codefarm.llm.api-key" to "test-key",
      )

  @AfterTest
  fun reset() {
    llm.requests.clear()
    llm.status = 200
  }

  @AfterAll fun stopLlm() = llm.close()

  @Test
  fun `answers with the model's answer`() {
    val response =
        client
            .toBlocking()
            .retrieve(
                HttpRequest.POST("/impl/api/ask", mapOf("question" to "2 + 2?")),
                AskResponse::class.java,
            )

    assertEquals(AskResponse("Four"), response)

    val (authorization, body) = llm.requests.single()
    assertEquals("Bearer test-key", authorization)
    assertContains(body, "\"model\":\"test/model\"")
    assertContains(body, "\"content\":\"2 + 2?\"")
  }

  @Test
  fun `refuses an empty question`() {
    val exception =
        kotlin.test.assertFailsWith<HttpClientResponseException> {
          client
              .toBlocking()
              .exchange<Any, Any>(HttpRequest.POST("/impl/api/ask", mapOf("question" to " ")))
        }

    assertEquals(HttpStatus.BAD_REQUEST, exception.status)
    assertEquals(0, llm.requests.size)
  }

  @Test
  fun `tells when the model's API fails`() {
    llm.status = 500

    val exception =
        kotlin.test.assertFailsWith<HttpClientResponseException> {
          client
              .toBlocking()
              .exchange<Any, Any>(HttpRequest.POST("/impl/api/ask", mapOf("question" to "2 + 2?")))
        }

    assertEquals(HttpStatus.BAD_GATEWAY, exception.status)
  }
}

@MicronautTest(environments = [localEnvironment])
class AskControllerWithoutKeyTest {
  @Inject @field:Client("/") lateinit var client: HttpClient

  @Test
  fun `tells that no key is configured`() {
    val exception =
        kotlin.test.assertFailsWith<HttpClientResponseException> {
          client
              .toBlocking()
              .exchange<Any, Any>(HttpRequest.POST("/impl/api/ask", mapOf("question" to "2 + 2?")))
        }

    assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.status)
  }
}
