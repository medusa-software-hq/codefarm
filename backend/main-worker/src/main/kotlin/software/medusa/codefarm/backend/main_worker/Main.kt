package software.medusa.codefarm.backend.main_worker

import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.domain_logic.createServices
import software.medusa.codefarm.backend.gcp_support.Hearing
import software.medusa.codefarm.backend.gcp_support.clusterChannel
import software.medusa.codefarm.backend.gcp_support.clusterDatabase
import software.medusa.codefarm.backend.gcp_support.clusterSecrets
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.worker.WorkerSettings
import software.medusa.codefarm.backend.worker.agent.modelSettings
import software.medusa.codefarm.backend.worker.github.GitHub
import software.medusa.codefarm.backend.worker.startWorker
import software.medusa.codefarm.backend.worker.workspace.SpritesSettings
import software.medusa.codefarm.backend.worker.workspace.SpritesWorkspaces

private val logger = LoggerFactory.getLogger("software.medusa.codefarm.backend.main_worker.Main")

/**
 * Runs the worker over the cluster's database until the process is asked to stop, woken by the jobs
 * the API creates through Postgres.
 *
 * Its keys come from Secret Manager, once. Without one it fails to start: Kubernetes restarts it,
 * with a growing delay, until the secret has a version, and the pod shows that it can't run.
 */
fun main() {
  val secrets = clusterSecrets()
  val database = clusterDatabase(secrets)
  val llmKey = secrets.read("llm-api-key")
  val githubToken = secrets.read("github-token")
  val spritesToken = secrets.read("sprites-token")
  val settings =
      WorkerSettings(
          model = modelSettings { llmKey },
          workspaces = SpritesWorkspaces(SpritesSettings({ spritesToken })),
          codeHost = GitHub({ githubToken }),
      )

  val dataSource = Database.connect(database.jdbcUrl, database.user, database.password)
  val channel = clusterChannel(Hearing.ChangesAndJobs)
  val services = createServices(dataSource, herald = channel, lookout = channel, bell = channel)
  val worker = startWorker(services, channel, settings)
  // On SIGTERM, the worker gives its jobs back, so the next process needn't wait for the leases
  Runtime.getRuntime()
      .addShutdownHook(
          Thread {
            worker.close()
            channel.close()
          }
      )
  logger.info("Running")
  Thread.currentThread().join()
}
