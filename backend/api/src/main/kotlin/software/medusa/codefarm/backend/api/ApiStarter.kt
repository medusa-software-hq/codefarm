package software.medusa.codefarm.backend.api

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.withContext
import software.medusa.codefarm.backend.core.callerEmailKey

/** The API, running; closing it stops it. */
interface ApiHandle : AutoCloseable {
  /** The port it listens on. */
  val port: Int
}

/** The API's routes: `/healthz` for the load balancer, and every method under `/api/`. */
fun Application.api(callers: CallerSource) {
  install(ContentNegotiation) { json(apiJson) }

  // Names each request's caller in the logs written while handling it
  intercept(ApplicationCallPipeline.Monitoring) {
    val logContext = buildMap { callers.emailOf(context)?.let { put(callerEmailKey, it) } }
    withContext(MDCContext(logContext)) { proceed() }
  }

  routing {
    // What the load balancer's health checks and Kubernetes' probes ask; open to anyone
    get("/healthz") { call.respondText("ok", ContentType.Text.Plain, HttpStatusCode.OK) }

    route("/api") {
      install(Authentication) { this.callers = callers }

      helloMethods()
    }
  }
}

/** API starter. */
data object ApiStarter {
  /** Starts the API on [port] (0 for any free one). */
  fun start(port: Int, callers: CallerSource): ApiHandle {
    val server = embeddedServer(CIO, port = port) { api(callers) }.start(wait = false)
    val boundPort = runBlocking { server.engine.resolvedConnectors().first().port }

    return object : ApiHandle {
      override val port = boundPort

      override fun close() = server.stop(gracePeriodMillis = 1_000, timeoutMillis = 5_000)
    }
  }
}
