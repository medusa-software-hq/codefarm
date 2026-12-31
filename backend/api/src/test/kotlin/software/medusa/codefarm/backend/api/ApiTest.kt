package software.medusa.codefarm.backend.api

import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import software.medusa.codefarm.backend.core.inquiry.InquiryManager
import software.medusa.codefarm.backend.local_helpers.InMemoryTopic
import software.medusa.codefarm.backend.local_helpers.LocalPostgres

class ApiTest {
  private val inquiryManager = InquiryManager(LocalPostgres.createDatabase())
  private val inquiryAsker = InquiryAsker(inquiryManager, InMemoryTopic())

  private fun apiTest(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
    application {
      api(FixedAuthenticationMode("someone@example.com"), inquiryManager, inquiryAsker)
    }
    block()
  }

  private suspend fun ApplicationTestBuilder.sayHello(
      body: String,
      contentType: ContentType = ContentType.Application.Json,
  ): HttpResponse =
      client.post("/api/sayHello") {
        contentType(contentType)
        setBody(body)
      }

  @Test
  fun `answers health checks`() = apiTest {
    assertEquals("ok", client.get("/healthz").bodyAsText())
  }

  @Test
  fun greets() = apiTest {
    val response = sayHello("""{"name":"Jakub"}""")
    assertEquals(HttpStatusCode.OK, response.status)
    assertEquals("""{"message":"Hello, Jakub, from Codefarm gen3"}""", response.bodyAsText())
  }

  @Test
  fun `refuses requests that aren't JSON of the method's shape`() = apiTest {
    for (body in listOf("{}", "{oops", "", "null")) {
      val response = sayHello(body)
      assertEquals(HttpStatusCode.BadRequest, response.status, body)
      assertEquals(
          """{"error":{"code":"invalid_request","message":"The body isn't JSON of the shape this method takes."}}""",
          response.bodyAsText(),
          body,
      )
    }
  }

  @Test
  fun `refuses requests of another content type`() = apiTest {
    val response = sayHello("""{"name":"Jakub"}""", contentType = ContentType.Text.CSV)
    assertEquals(HttpStatusCode.UnsupportedMediaType, response.status)
    assertContains(response.bodyAsText(), "unsupported_media_type")
  }

  private class NotSerializable

  @Test
  fun `doesn't blame the caller for a request class that can't be read`() = testApplication {
    application {
      install(ContentNegotiation) { json(apiJson) }
      routing { rpc<NotSerializable, SayHelloResponse>("broken") { SayHelloResponse("") } }
    }
    val response =
        client.post("/broken") {
          contentType(ContentType.Application.Json)
          setBody("{}")
        }
    assertEquals(HttpStatusCode.InternalServerError, response.status)
  }
}
