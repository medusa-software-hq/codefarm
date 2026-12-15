package software.medusa.codefarm.backend.main

import javax.sql.DataSource
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.api.ApiStarter
import software.medusa.codefarm.backend.api.CallerSource
import software.medusa.codefarm.backend.api.iapCallerSource
import software.medusa.codefarm.backend.channel.InMemoryChannel
import software.medusa.codefarm.backend.channel.InMemoryJobBell
import software.medusa.codefarm.backend.common.GoogleSecrets
import software.medusa.codefarm.backend.service.createServices
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.worker.WorkerSettings
import software.medusa.codefarm.backend.worker.agent.ModelSettings
import software.medusa.codefarm.backend.worker.github.GitHub
import software.medusa.codefarm.backend.worker.startWorker
import software.medusa.codefarm.backend.worker.workspace.SpritesSettings
import software.medusa.codefarm.backend.worker.workspace.SpritesWorkspaces

/** The port the Deployment's container exposes, and its Service routes to, behind IAP. */
private const val port = 8080

private val logger = LoggerFactory.getLogger("software.medusa.codefarm.backend.main.Main")

/**
 * The API and the worker in one process, over [dataSource], telling callers by [callers]; returns
 * once the process is asked to stop.
 */
fun runAll(dataSource: DataSource, callers: CallerSource, worker: WorkerSettings?) {
  val channel = InMemoryChannel()
  val bell = InMemoryJobBell()
  val services = createServices(dataSource, herald = channel, lookout = channel, bell = bell)

  // Without the worker's secrets, jobs wait in Postgres, which is all the outbox promises
  val running = worker?.let { startWorker(services, bell, it) }
  if (running == null) logger.warn("The worker isn't configured, so jobs wait")
  // On SIGTERM, the worker gives its jobs back, so the next process needn't wait for the leases
  running?.let { Runtime.getRuntime().addShutdownHook(Thread(it::close)) }

  ApiStarter.start(port, services, callers).use {
    logger.info("Listening on port {}", it.port)
    Thread.currentThread().join()
  }
}

/**
 * In the cluster: the database's password and the worker's keys come from Secret Manager, the rest
 * of the database's settings from the environment, and IAP names callers.
 */
fun main() {
  runAll(connect(clusterDatabaseConnection()), iapCallerSource, clusterWorkerSettings())
}

/**
 * The worker's settings from Secret Manager; null, with a warning, while a secret has no version.
 */
private fun clusterWorkerSettings(): WorkerSettings? {
  val project = System.getenv("CODEFARM_SECRETS_PROJECT")?.takeIf { it.isNotBlank() } ?: return null
  val secrets = GoogleSecrets(project)
  @Suppress("TooGenericExceptionCaught")
  return try {
    val llmKey = secrets.read("llm-api-key")
    val githubToken = secrets.read("github-token")
    val spritesToken = secrets.read("sprites-token")
    WorkerSettings(
        model = modelSettings { llmKey },
        workspaces = SpritesWorkspaces(SpritesSettings({ spritesToken })),
        codeHost = GitHub({ githubToken }),
    )
  } catch (e: Exception) {
    logger.warn("Reading the worker's secrets failed: {}", e.message)
    null
  }
}

/** The model the worker asks: `CODEFARM_MODEL`, or the default, through OpenRouter. */
fun modelSettings(apiKey: () -> String): ModelSettings =
    System.getenv("CODEFARM_MODEL")?.takeIf { it.isNotBlank() }?.let { ModelSettings(apiKey, it) }
        ?: ModelSettings(apiKey)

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
