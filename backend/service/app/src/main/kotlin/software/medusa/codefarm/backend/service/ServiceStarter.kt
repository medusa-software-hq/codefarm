package software.medusa.codefarm.backend.service

import io.micronaut.context.ApplicationContext
import io.micronaut.runtime.server.EmbeddedServer
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.RepositoryStore
import software.medusa.codefarm.backend.storage.TaskGraphStore
import software.medusa.codefarm.backend.storage.TaskStore

/** The service, running; closing it stops it. */
interface ServiceHandle : AutoCloseable {
  /** The port it listens on. */
  val port: Int
}

/** Service starter. */
data object ServiceStarter {
  /**
   * Starts the service on [port] (0 for any free one), keeping tasks in the database at
   * [databaseUrl], telling who calls by [callerSource], and waking the worker by [workerWake].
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
  ): ServiceHandle {
    val dataSource = Database.connect(databaseUrl)

    // A start that fails here must not leave the pool open behind it
    runCatching { Database.migrate(dataSource) }.onFailure { dataSource.close() }.getOrThrow()

    val context = runCatching {
      ApplicationContext.builder()
          .banner(false)
          .deduceEnvironment(false)
          .eagerInitSingletons(true)
          .singletons(
              CallerFilter(callerSource),
              TaskController(TaskStore(dataSource), workerWake),
              CycleController(CycleStore(dataSource), workerWake),
              TaskGraphController(TaskGraphStore(dataSource)),
              RepositoryController(RepositoryStore(dataSource)),
          )
          .properties(
              mapOf("micronaut.application.name" to "service", "micronaut.server.port" to port)
          )
          .start()
    }
        .onFailure { dataSource.close() }
        .getOrThrow()

    val server = runCatching {
      context.getBean(EmbeddedServer::class.java).start()
    }
        .onFailure {
          context.close()
          dataSource.close()
        }
        .getOrThrow()

    return object : ServiceHandle {
      override val port = server.port

      override fun close() {
        server.close()
        context.close()
        dataSource.close()
      }
    }
  }
}
