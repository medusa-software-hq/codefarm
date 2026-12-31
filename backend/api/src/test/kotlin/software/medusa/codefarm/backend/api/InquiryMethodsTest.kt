package software.medusa.codefarm.backend.api

import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import software.medusa.codefarm.backend.core.inquiry.InquiryManager
import software.medusa.codefarm.backend.local_helpers.InMemoryTopic
import software.medusa.codefarm.backend.local_helpers.LocalPostgres

class InquiryMethodsTest {
  private val inquiryManager = InquiryManager(LocalPostgres.createDatabase())
  private val inquiryAsker = InquiryAsker(inquiryManager, InMemoryTopic())

  @Test
  fun `asks an inquiry and lists it`() = testApplication {
    application {
      api(FixedAuthenticationMode("someone@example.com"), inquiryManager, inquiryAsker)
    }

    suspend fun call(method: String, body: String) =
        client
            .post("/api/$method") {
              contentType(ContentType.Application.Json)
              setBody(body)
            }
            .also { assertEquals(HttpStatusCode.OK, it.status) }
            .let { Json.parseToJsonElement(it.bodyAsText()).jsonObject }

    val asked = call("askInquiry", """{"question":"What's the weather in Paris?"}""")
    val inquiry = call("listInquiries", "{}").getValue("inquiries").jsonArray.single().jsonObject

    assertEquals(asked["inquiryId"], inquiry["id"])
    assertEquals("What's the weather in Paris?", inquiry["question"]?.jsonPrimitive?.content)
    assertEquals("""{"type":"waiting"}""", inquiry["state"].toString())
  }
}
