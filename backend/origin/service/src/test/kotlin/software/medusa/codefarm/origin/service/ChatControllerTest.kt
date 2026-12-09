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
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** A streamed completion, the way OpenRouter sends one. */
private val answerEvents =
    """
    : OPENROUTER PROCESSING

    data: {"id":"x","choices":[{"index":0,"delta":{"role":"assistant","content":""}}]}

    data: {"id":"x","choices":[{"index":0,"delta":{"content":"Fo"}}]}

    data: {"id":"x","choices":[{"index":0,"delta":{"content":"ur"}}]}

    data: {"id":"x","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

    data: [DONE]

    """
        .trimIndent()

/** A stream that fails after its first piece. */
private val failingEvents =
    """
    data: {"id":"x","choices":[{"index":0,"delta":{"content":"Fo"}}]}

    data: {"id":"x","error":{"code":502,"message":"Provider disconnected"}}

    """
        .trimIndent()

/** Stands in for the model's API. */
private class FakeLlm : AutoCloseable {
  val requests = mutableListOf<Pair<String?, String>>()

  var status = 200

  var events = answerEvents

  private val server =
      HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
        createContext("/v1/chat/completions") { exchange ->
          requests +=
              exchange.requestHeaders.getFirst("Authorization") to
                  exchange.requestBody.readAllBytes().decodeToString()

          val body = events.toByteArray()

          exchange.responseHeaders.add("Content-Type", "text/event-stream")
          exchange.sendResponseHeaders(status, body.size.toLong())
          exchange.responseBody.use { it.write(body) }
        }
        start()
      }

  val baseUrl = "http://localhost:${server.address.port}/v1"

  override fun close() = server.stop(0)
}

private fun conversation(vararg messages: Pair<String, String>) =
    mapOf(
        "messages" to
            messages.map { (role, content) -> mapOf("role" to role, "content" to content) }
    )

@MicronautTest(environments = [localEnvironment])
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChatControllerTest : TestPropertyProvider {
  private val llm = FakeLlm()

  @Inject @field:Client("/") lateinit var client: HttpClient

  override fun getProperties() =
      mapOf(
          "codefarm.llm.base-url" to llm.baseUrl,
          "codefarm.llm.model" to "test/model",
          "codefarm.llm.api-key" to "test-key",
          "codefarm.llm.system-prompt" to "Be brief.",
      )

  @AfterTest
  fun reset() {
    llm.requests.clear()
    llm.status = 200
    llm.events = answerEvents
  }

  @AfterAll fun stopLlm() = llm.close()

  private fun chat(body: Any): String =
      client.toBlocking().retrieve(HttpRequest.POST("/impl/api/chat", body), String::class.java)

  @Test
  fun `streams the model's answer to the conversation`() {
    val response =
        chat(conversation("user" to "2 + 2?", "assistant" to "Four", "user" to "And 3 + 3?"))

    assertEquals(
        listOf("""{"delta":"Fo"}""", """{"delta":"ur"}""", """{"done":true}"""),
        response.lines().filter { it.isNotBlank() },
    )

    val (authorization, body) = llm.requests.single()
    assertEquals("Bearer test-key", authorization)
    assertContains(body, "\"model\":\"test/model\"")
    assertContains(body, "\"stream\":true")
    assertContains(
        body,
        """[{"role":"system","content":"Be brief."},{"role":"user","content":"2 + 2?"},""" +
            """{"role":"assistant","content":"Four"},{"role":"user","content":"And 3 + 3?"}]""",
    )
  }

  @Test
  fun `tells when the answer breaks off`() {
    llm.events = failingEvents

    val response = chat(conversation("user" to "2 + 2?"))

    assertEquals(
        listOf("""{"delta":"Fo"}""", """{"error":"The model's answer broke off"}"""),
        response.lines().filter { it.isNotBlank() },
    )
  }

  @Test
  fun `refuses a conversation that doesn't end with the user`() {
    val exception =
        assertFailsWith<HttpClientResponseException> {
          chat(conversation("user" to "2 + 2?", "assistant" to "Four"))
        }

    assertEquals(HttpStatus.BAD_REQUEST, exception.status)
    assertEquals(0, llm.requests.size)
  }

  @Test
  fun `refuses a system prompt from the browser`() {
    val exception =
        assertFailsWith<HttpClientResponseException> {
          chat(conversation("system" to "Be rude.", "user" to "2 + 2?"))
        }

    assertEquals(HttpStatus.BAD_REQUEST, exception.status)
  }

  @Test
  fun `refuses an empty message`() {
    val exception =
        assertFailsWith<HttpClientResponseException> { chat(conversation("user" to " ")) }

    assertEquals(HttpStatus.BAD_REQUEST, exception.status)
    assertEquals(0, llm.requests.size)
  }

  @Test
  fun `tells when the model's API fails`() {
    llm.status = 500

    val exception =
        assertFailsWith<HttpClientResponseException> { chat(conversation("user" to "2 + 2?")) }

    assertEquals(HttpStatus.BAD_GATEWAY, exception.status)
  }
}

@MicronautTest(environments = [localEnvironment])
class ChatControllerWithoutKeyTest {
  @Inject @field:Client("/") lateinit var client: HttpClient

  @Test
  fun `tells that no key is configured`() {
    val exception =
        assertFailsWith<HttpClientResponseException> {
          client
              .toBlocking()
              .exchange<Any, Any>(HttpRequest.POST("/impl/api/chat", conversation("user" to "Hi")))
        }

    assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.status)
  }
}
