package software.medusa.codefarm.backend.main_primary

import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.domain_logic.createServices
import software.medusa.codefarm.backend.gcp_support.Hearing
import software.medusa.codefarm.backend.gcp_support.clusterChannel
import software.medusa.codefarm.backend.gcp_support.clusterDatabase
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.web_api.ApiStarter
import software.medusa.codefarm.backend.web_api.iapCallerSource

/** The port the Deployment's container exposes, and its Service routes to, behind IAP. */
private const val port = 8080

private val logger = LoggerFactory.getLogger("software.medusa.codefarm.backend.main_primary.Main")

/**
 * The primary image's one entry point, so that it stays one even as a native binary: `serve` (the
 * default) answers the API until the process is asked to stop; `migrate` migrates the database and
 * returns, as a step of its own before a new version starts.
 */
fun main(args: Array<String>) {
  when (val command = args.firstOrNull() ?: "serve") {
    "serve" -> serve()
    "migrate" -> migrate()
    else -> error("Unknown command $command; expected serve or migrate")
  }
}

/**
 * Answers the API over the cluster's database, telling callers by IAP. The worker runs in a
 * Deployment of its own; the two hear each other's changes and jobs through Pub/Sub.
 */
private fun serve() {
  val database = clusterDatabase()
  val dataSource = Database.connect(database.jdbcUrl, database.user, database.password)
  val channel = clusterChannel(Hearing.Changes)
  val services = createServices(dataSource, herald = channel, lookout = channel, bell = channel)
  Runtime.getRuntime().addShutdownHook(Thread(channel::close))

  ApiStarter.start(port, services, iapCallerSource).use {
    logger.info("Listening on port {}", it.port)
    Thread.currentThread().join()
  }
}

private fun migrate() {
  val database = clusterDatabase()
  Database.connect(database.jdbcUrl, database.user, database.password).use { Database.migrate(it) }
  logger.info("Migrated the database")
}
