package software.medusa.codefarm.backend.api

import io.micronaut.context.ApplicationContext
import io.micronaut.runtime.server.EmbeddedServer

/** The service, running; closing it stops it. */
interface ApiHandle : AutoCloseable {
  /** The port it listens on. */
  val port: Int
}

/** Service starter. */
data object ApiStarter {
  /**
   * Starts the service on [port] (0 for any free one). Every object is made here, before the server
   * starts, so a service that can't be wired fails to start rather than at its first request.
   */
  fun start(port: Int): ApiHandle {
    val context =
        ApplicationContext.builder()
            .banner(false)
            .deduceEnvironment(false)
            .eagerInitSingletons(true)
            .properties(
                mapOf(
                    "micronaut.application.name" to "codefarm",
                    "micronaut.server.port" to port,
                )
            )
            .start()

    val started = runCatching { context.getBean(EmbeddedServer::class.java).start() }
    val server = started.onFailure { context.close() }.getOrThrow()

    return object : ApiHandle {
      override val port = server.port

      override fun close() {
        server.close()
        context.close()
      }
    }
  }
}
