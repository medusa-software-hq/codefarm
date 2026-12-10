package software.medusa.codefarm.backend.service.gke

import java.net.URI
import software.medusa.codefarm.backend.common.requiredEnv
import software.medusa.codefarm.backend.common.requiredFileFromEnv
import software.medusa.codefarm.backend.service.HttpWorkerWake
import software.medusa.codefarm.backend.service.IapCallerSource
import software.medusa.codefarm.backend.service.ServiceStarter

/** The port the Deployment's container exposes, and its Service routes to. */
private const val port = 8080

/**
 * The service in the cluster, behind the Gateway and IAP: IAP names its callers, the database's URL
 * is a file mounted from Secret Manager (never printed: it holds the password), and the worker is
 * reached at its Service.
 */
fun main() {
  val databaseUrl = requiredFileFromEnv("CODEFARM_DATABASE_URL_FILE")
  val workerUrl = URI.create(requiredEnv("CODEFARM_WORKER_URL"))

  ServiceStarter.start(
          port = port,
          databaseUrl = databaseUrl,
          callerSource = IapCallerSource,
          workerWake = HttpWorkerWake(workerUrl),
      )
      .use { Thread.currentThread().join() }
}
