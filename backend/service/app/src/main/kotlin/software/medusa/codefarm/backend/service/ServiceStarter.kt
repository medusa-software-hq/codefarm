package software.medusa.codefarm.backend.service

import io.micronaut.context.ApplicationContext
import io.micronaut.runtime.server.EmbeddedServer
import javax.sql.DataSource
import software.medusa.codefarm.backend.storage.ApiKeyStore
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.RepositoryStore
import software.medusa.codefarm.backend.storage.TaskGraphStore
import software.medusa.codefarm.backend.storage.TaskStore

/** The service, running; closing it stops it. */
interface ServiceHandle : AutoCloseable {
  /** The port it listens on for the frontend, behind IAP. */
  val port: Int

  /** The port it listens on for programs, which call with API keys, if it opened one. */
  val apiPort: Int?
}

/** Service starter. */
data object ServiceStarter {
  /**
   * Starts the service on [port] (0 for any free one), keeping tasks in the database at
   * [databaseUrl], telling who calls by [callerSource], and waking the worker by [workerWake].
   *
   * Given [apiPort] (0 for any free one), it also serves the API there to programs, telling who
   * calls by their API keys alone. That port serves the same API, but not the keys' own, so a key
   * can't make or revoke keys; and the headers IAP sets mean nothing there. Its root, which
   * programs reach at [apiRootPath] of the host they call, names the API's OpenAPI document: the
   * port's own [apiPath] where it's called directly, the host's root behind the Gateway.
   *
   * The schema is brought up to date before the server listens, so no request meets a table that
   * isn't there yet; the worker never migrates. Every object is made here, before the server
   * starts, so a service that can't be wired fails to start rather than at its first request.
   */
  fun start(
      port: Int,
      databaseUrl: String,
      callerSource: CallerSource,
      workerWake: WorkerWake,
      apiPort: Int? = null,
      apiRootPath: String = "$apiPath/",
  ): ServiceHandle {
    val dataSource = Database.connect(databaseUrl)
    val opened = mutableListOf<AutoCloseable>(dataSource)

    fun closeAll() = opened.asReversed().forEach { runCatching { it.close() } }

    val started = runCatching {
      // A start that fails here must not leave the pool open behind it
      Database.migrate(dataSource)

      val main = serve(port, dataSource, callerSource, workerWake, manageApiKeys = true)
      opened += main
      val apiKeys = ApiKeyCallerSource(ApiKeyStore(dataSource))
      val api = apiPort?.let {
        serve(it, dataSource, apiKeys, workerWake, manageApiKeys = false, apiRootPath)
      }
      api?.let { opened += it }

      object : ServiceHandle {
        override val port = main.port
        override val apiPort = api?.port

        override fun close() = closeAll()
      }
    }

    return started.onFailure { closeAll() }.getOrThrow()
  }

  /**
   * Serves the API on [port], to callers told by [callerSource], and given [apiRootPath], its root
   * there, naming its OpenAPI document.
   */
  private fun serve(
      port: Int,
      dataSource: DataSource,
      callerSource: CallerSource,
      workerWake: WorkerWake,
      manageApiKeys: Boolean,
      apiRootPath: String? = null,
  ): Server {
    val context =
        ApplicationContext.builder()
            .banner(false)
            .deduceEnvironment(false)
            .eagerInitSingletons(true)
            .singletons(
                CallerFilter(callerSource),
                TaskController(TaskStore(dataSource), TaskGraphStore(dataSource), workerWake),
                CycleController(CycleStore(dataSource), workerWake),
                RepositoryController(RepositoryStore(dataSource)),
                ApiKeyStore(dataSource),
            )
            .properties(
                buildMap {
                  put("micronaut.application.name", "service")
                  put("micronaut.server.port", port)
                  put(manageApiKeysProperty, manageApiKeys.toString())
                  // Every field the OpenAPI document requires, even a null or an empty list
                  put("micronaut.serde.serialization.inclusion", "ALWAYS")
                  apiRootPath?.let {
                    put(apiRootPathProperty, it)
                    // The host and scheme the caller reached the API at, for the full URLs of
                    // its root: the Gateway keeps the host, and says the scheme it was called by
                    put("micronaut.server.host-resolution.host-header", "Host")
                    put("micronaut.server.host-resolution.protocol-header", "X-Forwarded-Proto")
                    put("micronaut.server.host-resolution.port-in-host", true)
                  }
                }
            )
            .start()

    val server = runCatching { context.getBean(EmbeddedServer::class.java).start() }

    return Server(context, server.onFailure { context.close() }.getOrThrow())
  }

  /** One of the service's servers, and the context it runs in. */
  private class Server(
      private val context: ApplicationContext,
      private val server: EmbeddedServer,
  ) : AutoCloseable {
    val port: Int
      get() = server.port

    override fun close() {
      server.close()
      context.close()
    }
  }
}
