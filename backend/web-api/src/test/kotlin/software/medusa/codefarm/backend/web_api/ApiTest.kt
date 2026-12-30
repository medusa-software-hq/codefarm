package software.medusa.codefarm.backend.web_api

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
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
  ): HttpResponse =
      client.post("/api/sayHello") {
        if (signedIn) header(iapEmailHeader, "accounts.google.com:someone@example.com")
        contentType(ContentType.Application.Json)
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
  fun `refuses requests of another shape`() = apiTest {
    val response = sayHello("{}")
    assertEquals(HttpStatusCode.BadRequest, response.status)
    assertContains(response.bodyAsText(), "invalid_request")
  }
}
