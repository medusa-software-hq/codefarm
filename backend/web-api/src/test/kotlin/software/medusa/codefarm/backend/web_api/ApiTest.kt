package software.medusa.codefarm.backend.web_api

import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import software.medusa.codefarm.backend.channel.InMemoryChannel
import software.medusa.codefarm.backend.channel.InMemoryJobBell
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.domain_logic.createServices
import software.medusa.codefarm.backend.storage.TestDatabase

class ApiTest {
  private val channel = InMemoryChannel()
  private val services = createServices(TestDatabase.create(), channel, channel, InMemoryJobBell())

  private fun apiTest(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
    application { api(services, iapCallerSource) }
    block()
  }

  private fun ApplicationTestBuilder.jsonClient() = createClient {
    install(ContentNegotiation) { json(apiJson) }
  }

  @Test
  fun `answers health checks`() = apiTest {
    assertEquals("ok", client.get("/healthz").bodyAsText())
  }

  @Test
  fun `refuses calls IAP didn't vouch for`() = apiTest {
    val response =
        client.post("/api/summarizeCycles") {
          contentType(ContentType.Application.Json)
          setBody("{}")
        }
    assertEquals(HttpStatusCode.Unauthorized, response.status)
    assertEquals(
        """{"error":{"code":"unauthenticated","message":"Nobody signed in."}}""",
        response.bodyAsText(),
    )
  }

  @Test
  fun `plans a task end to end`() = apiTest {
    val client = jsonClient()
    suspend fun <T> call(
        method: String,
        body: Any,
        read: suspend (io.ktor.client.statement.HttpResponse) -> T,
    ): T {
      val response =
          client.post("/api/$method") {
            header(iapEmailHeader, "accounts.google.com:someone@example.com")
            contentType(ContentType.Application.Json)
            setBody(body)
          }
      assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
      return read(response)
    }

    call("addRepository", AddRepositoryRequest("medusa-software-hq/codefarm")) {}
    val cycles =
        call("summarizeCycles", SummarizeCyclesRequest()) { it.body<SummarizeCyclesResponse>() }
    val cycle = cycles.cycleSummaries.single()
    assertEquals(CycleState.Stopped, cycle.state)

    val created =
        call(
            "createTask",
            CreateTaskRequest(
                cycle.id,
                "Say hi",
                "Say hi",
                listOf(
                    software.medusa.codefarm.backend.core.RepositoryName(
                        "medusa-software-hq/codefarm"
                    )
                ),
            ),
        ) {
          it.body<CreateTaskResponse>()
        }
    val dump = call("dumpCycle", DumpCycleRequest(cycle.id)) { it.body<DumpCycleResponse>() }
    assertEquals("Say hi", dump.cycleDump.taskDumpById.getValue(created.id).definition.title)

    val text = call("dumpCycle", DumpCycleRequest(cycle.id)) { it.bodyAsText() }
    assert(text.contains(""""stage":"draft"""")) { text }

    call("runCycle", RunCycleRequest(cycle.id)) {}
    val running = call("dumpCycle", DumpCycleRequest(cycle.id)) { it.bodyAsText() }
    assert(running.contains(""""stage":"work"""")) { running }
    assert(running.contains(""""state":{"type":"inProgress","stuck":false}""")) { running }
    call("stopCycle", StopCycleRequest(cycle.id)) {}
  }

  @Test
  fun `a program acts as the person whose API key it sends, until it's revoked`() = apiTest {
    val client = jsonClient()
    val asPerson: io.ktor.client.request.HttpRequestBuilder.() -> Unit = {
      header(iapEmailHeader, "accounts.google.com:someone@example.com")
    }
    suspend fun post(
        method: String,
        body: Any,
        auth: io.ktor.client.request.HttpRequestBuilder.() -> Unit,
    ) =
        client.post("/api/$method") {
          auth()
          contentType(ContentType.Application.Json)
          setBody(body)
        }

    val created =
        post("createApiKey", CreateApiKeyRequest("CI"), asPerson).body<CreateApiKeyResponse>()
    val asProgram: io.ktor.client.request.HttpRequestBuilder.() -> Unit = {
      header(HttpHeaders.Authorization, "Bearer ${created.key}")
    }
    val viaKey = post("summarizeCycles", SummarizeCyclesRequest(), asProgram)
    assertEquals(HttpStatusCode.OK, viaKey.status)
    val viaIap = post("summarizeCycles", SummarizeCyclesRequest(), asPerson)
    assertEquals(viaIap.bodyAsText(), viaKey.bodyAsText())

    val keys = post("dumpApiKeys", DumpApiKeysRequest(), asPerson).body<DumpApiKeysResponse>()
    val key = keys.apiKeyDumps.single()
    assertEquals("CI", key.name)
    assertEquals(created.key.take(10), key.prefix)
    assertNotNull(key.lastUsedAt)

    assertEquals(
        HttpStatusCode.OK,
        post("revokeApiKey", RevokeApiKeyRequest(created.id), asPerson).status,
    )
    val refused = post("summarizeCycles", SummarizeCyclesRequest(), asProgram)
    assertEquals(HttpStatusCode.Unauthorized, refused.status)
    assertTrue(refused.bodyAsText().contains("invalid_api_key"))
  }

  @Test
  fun `says which requests it can't read`() = apiTest {
    val response =
        client.post("/api/dumpCycle") {
          header(iapEmailHeader, "accounts.google.com:someone@example.com")
          contentType(ContentType.Application.Json)
          setBody("""{"id":"not a UUID"}""")
        }
    assertEquals(HttpStatusCode.BadRequest, response.status)
  }
}
