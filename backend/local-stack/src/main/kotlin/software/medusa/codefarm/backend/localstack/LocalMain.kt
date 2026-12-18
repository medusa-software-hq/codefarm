package software.medusa.codefarm.backend.localstack

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.nio.file.Path
import java.sql.Connection
import javax.sql.DataSource
import kotlin.io.path.createDirectories
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.channel.PostgresChannel
import software.medusa.codefarm.backend.domain.createServices
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.webapi.ApiStarter
import software.medusa.codefarm.backend.webapi.fixedCallerSource
import software.medusa.codefarm.backend.worker.WorkerSettings
import software.medusa.codefarm.backend.worker.agent.modelSettings
import software.medusa.codefarm.backend.worker.github.GitHub
import software.medusa.codefarm.backend.worker.startWorker
import software.medusa.codefarm.backend.worker.workspace.LocalWorkspaces
import software.medusa.codefarm.backend.worker.workspace.SpritesSettings
import software.medusa.codefarm.backend.worker.workspace.SpritesWorkspaces

private const val port = 8080

private val logger = LoggerFactory.getLogger("software.medusa.codefarm.backend.localstack.Main")

/**
 * Codefarm on a developer's machine, the API and the worker in one process: over
 * `CODEFARM_DATABASE_URL` if it's set, or else a fresh embedded PostgreSQL, migrated; with
 * `CODEFARM_LOCAL_CALLER` (or `dev@localhost`) as the one caller, as there is no IAP. They talk
 * through Postgres as in the cluster, so what works here works across processes.
 */
fun main() {
  val (dataSource, listen) = localDatabase()
  val caller = System.getenv("CODEFARM_LOCAL_CALLER")?.takeIf { it.isNotBlank() } ?: "dev@localhost"
  val channel = PostgresChannel(dataSource, listen)
  val services = createServices(dataSource, herald = channel, lookout = channel, bell = channel)

  val worker = localWorkerSettings()?.let { startWorker(services, channel, it) }
  if (worker == null) logger.warn("The worker isn't configured, so jobs wait")
  Runtime.getRuntime()
      .addShutdownHook(
          Thread {
            worker?.close()
            channel.close()
          }
      )

  ApiStarter.start(port, services, fixedCallerSource(caller)).use {
    logger.info("Listening on port {}", it.port)
    Thread.currentThread().join()
  }
}

/** The database to use, and how to open a connection of its own to it. */
private fun localDatabase(): Pair<DataSource, () -> Connection> {
  val connection = databaseUrl()?.let(::databaseConnectionOf)
  if (connection != null) {
    return Database.connect(connection.jdbcUrl, connection.user, connection.password) to
        connection::open
  }
  val embedded = EmbeddedPostgres.start().postgresDatabase.also { Database.migrate(it) }
  return embedded to { embedded.connection }
}

/**
 * The worker, if `CODEFARM_LLM_API_KEY` and `CODEFARM_GITHUB_TOKEN` are set: in Sprites if
 * `CODEFARM_SPRITES_TOKEN` is, or else in folders under the temporary directory, unisolated.
 */
private fun localWorkerSettings(): WorkerSettings? {
  fun env(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() }
  val llmKey = env("CODEFARM_LLM_API_KEY") ?: return null
  val githubToken = env("CODEFARM_GITHUB_TOKEN") ?: return null
  val workspaces =
      env("CODEFARM_SPRITES_TOKEN")?.let { SpritesWorkspaces(SpritesSettings({ it })) }
          ?: LocalWorkspaces(
              Path.of(System.getProperty("java.io.tmpdir"), "codefarm-workspaces")
                  .createDirectories()
          )
  return WorkerSettings(modelSettings { llmKey }, workspaces, GitHub({ githubToken }))
}
