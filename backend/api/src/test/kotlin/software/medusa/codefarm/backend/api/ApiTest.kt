package software.medusa.codefarm.backend.api

import io.ktor.client.request.get
import io.ktor.client.request.header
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

class ApiTest {
  private fun apiTest(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
    application { api(iapCallerSource) }
    block()
  }

  private suspend fun ApplicationTestBuilder.sayHello(
      body: String,
      signedIn: Boolean = true,
      contentType: ContentType = ContentType.Application.Json,
  ): HttpResponse =
      client.post("/api/sayHello") {
        if (signedIn) header(iapEmailHeader, "accounts.google.com:someone@example.com")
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
  fun `refuses calls IAP didn't vouch for`() = apiTest {
    val response = sayHello("""{"name":"Jakub"}""", signedIn = false)
    assertEquals(HttpStatusCode.Unauthorized, response.status)
    assertEquals(
        """{"error":{"code":"unauthenticated","message":"Nobody signed in."}}""",
        response.bodyAsText(),
    )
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
