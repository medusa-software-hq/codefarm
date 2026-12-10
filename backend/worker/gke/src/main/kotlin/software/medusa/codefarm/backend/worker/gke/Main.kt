package software.medusa.codefarm.backend.worker.gke

import java.nio.file.Files
import java.nio.file.Path
import software.medusa.codefarm.backend.common.requiredEnv
import software.medusa.codefarm.backend.common.requiredFileFromEnv
import software.medusa.codefarm.backend.worker.LlmSettings
import software.medusa.codefarm.backend.worker.WorkerStarter

/** The port the Deployment's container exposes, and its Service routes to. */
private const val port = 8080

/**
 * The worker in the cluster: the database's URL and the model's API key are files mounted from
 * Secret Manager (never printed). The key's file is read again for every question, so a new version
 * reaches the worker without a restart.
 */
fun main() {
  val databaseUrl = requiredFileFromEnv("CODEFARM_DATABASE_URL_FILE")
  val apiKeyFile = Path.of(requiredEnv("CODEFARM_LLM_API_KEY_FILE"))

  WorkerStarter.start(
          port = port,
          databaseUrl = databaseUrl,
          llm = LlmSettings(apiKey = { Files.readString(apiKeyFile).trim() }),
      )
      .use { Thread.currentThread().join() }
}
