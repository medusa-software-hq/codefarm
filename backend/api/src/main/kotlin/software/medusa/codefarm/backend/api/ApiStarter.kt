package software.medusa.codefarm.backend.api

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import software.medusa.codefarm.backend.common.callerEmailKey
import software.medusa.codefarm.backend.common.traceIdKey
import software.medusa.codefarm.backend.service.Services

/** The API, running; closing it stops it. */
interface ApiHandle : AutoCloseable {
  /** The port it listens on. */
  val port: Int
}

/** The trace context header, as the W3C defines it; its second field is the trace ID. */
private val traceparentPattern = Regex("^[0-9a-f]{2}-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}$")

@Serializable data class SayHelloRequest(val name: String)

@Serializable data class SayHelloResponse(val message: String)

/** The API's routes: `/healthz` for the load balancer, and every method under `/api/`. */
fun Application.api(services: Services, callers: CallerSource) {
  install(ContentNegotiation) { json(apiJson) }

  // Names each request's trace and caller in the logs written while handling it
  intercept(ApplicationCallPipeline.Monitoring) {
    val traceId =
        context.request.header("traceparent")?.let {
          traceparentPattern.matchEntire(it)?.groupValues?.get(1)
        }
    val logContext = buildMap {
      traceId?.let { put(traceIdKey, it) }
      callers.emailOf(context)?.let { put(callerEmailKey, it) }
    }
    withContext(MDCContext(logContext)) { proceed() }
  }

  routing {
    // What the load balancer's health checks and Kubernetes' probes ask; open to anyone
    get("/healthz") { call.respondText("ok", ContentType.Text.Plain, HttpStatusCode.OK) }

    route("/api") {
      install(Authentication) {
        this.callers = callers
        this.persons = services.persons
      }

      rpc("sayHello") { _, request: SayHelloRequest ->
        ok(SayHelloResponse("Hello, ${request.name}, from Codefarm gen2"))
      }
      cycleMethods(services.cycles)
      taskMethods(services.tasks)
      repositoryMethods(services.repositories)
    }
  }
}

/** API starter. */
data object ApiStarter {
  /** Starts the API on [port] (0 for any free one). */
  fun start(port: Int, services: Services, callers: CallerSource): ApiHandle {
    val server = embeddedServer(Netty, port = port) { api(services, callers) }.start(wait = false)
    val boundPort = runBlocking { server.engine.resolvedConnectors().first().port }

    return object : ApiHandle {
      override val port = boundPort

      override fun close() = server.stop(gracePeriodMillis = 1_000, timeoutMillis = 5_000)
    }
  }
}
