package software.medusa.codefarm.backend.main

import javax.sql.DataSource
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.api.ApiStarter
import software.medusa.codefarm.backend.api.CallerSource
import software.medusa.codefarm.backend.api.iapCallerSource
import software.medusa.codefarm.backend.channel.InMemoryChannel
import software.medusa.codefarm.backend.channel.InMemoryJobBell
import software.medusa.codefarm.backend.service.createServices
import software.medusa.codefarm.backend.storage.Database

/** The port the Deployment's container exposes, and its Service routes to, behind IAP. */
private const val port = 8080

private val logger = LoggerFactory.getLogger("software.medusa.codefarm.backend.main.Main")

/**
 * The API and the worker in one process, over [dataSource], telling callers by [callers]; returns
 * once the process is asked to stop.
 */
fun runAll(dataSource: DataSource, callers: CallerSource) {
  val channel = InMemoryChannel()
  // The worker that rings answers comes with the first job handlers; until then, jobs wait in
  // Postgres, which is all the outbox promises
  val bell = InMemoryJobBell()
  val services = createServices(dataSource, herald = channel, lookout = channel, bell = bell)

  ApiStarter.start(port, services, callers).use {
    logger.info("Listening on port {}", it.port)
    Thread.currentThread().join()
  }
}

/**
 * In the cluster: the database's password comes from Secret Manager, the rest of its settings from
 * the environment, and IAP names callers.
 */
fun main() {
  runAll(connect(clusterDatabaseConnection()), iapCallerSource)
}

/** Migrates the database, as a step of its own before a new version starts. */
object Migrate {
  @JvmStatic
  fun main(args: Array<String>) {
    connect(clusterDatabaseConnection()).use { Database.migrate(it) }
    logger.info("Migrated the database")
  }
}

/** A pool of connections to the database at [url]. */
fun connect(url: String) = connect(databaseConnectionOf(url))

/** A pool of connections to the database [connection] names. */
fun connect(connection: DatabaseConnection) =
    Database.connect(connection.jdbcUrl, connection.user, connection.password)
