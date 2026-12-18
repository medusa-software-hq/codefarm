package software.medusa.codefarm.backend.service.gke

import java.net.URI
import software.medusa.codefarm.backend.common.requiredEnv
import software.medusa.codefarm.backend.common.requiredFileFromEnv
import software.medusa.codefarm.backend.service.HttpWorkerWake
import software.medusa.codefarm.backend.service.IapCallerSource
import software.medusa.codefarm.backend.service.ServiceStarter

/** The port the Deployment's container exposes, and its Service routes to, behind IAP. */
private const val port = 8080

/** The port programs reach the API at, with API keys, through a Service IAP isn't on for. */
private const val apiPort = 8082

/** Where programs reach the API's root: the Gateway serves it at its host's root. */
private const val apiRootPath = "/"

/**
 * The service in the cluster, behind the Gateway: IAP names its callers at [port], and their API
 * keys name programs' at [apiPort], which IAP isn't on for. The database's URL is a file mounted
 * from Secret Manager (never printed: it holds the password), and the worker is reached at its
 * Service.
 */
fun main() {
  val databaseUrl = requiredFileFromEnv("CODEFARM_DATABASE_URL_FILE")
  val workerUrl = URI.create(requiredEnv("CODEFARM_WORKER_URL"))

  ServiceStarter.start(
          port = port,
          databaseUrl = databaseUrl,
          callerSource = IapCallerSource,
          workerWake = HttpWorkerWake(workerUrl),
          apiPort = apiPort,
          apiRootPath = apiRootPath,
      )
      .use { Thread.currentThread().join() }
}
