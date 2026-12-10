package software.medusa.codefarm.backend.worker.gke

import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import software.medusa.codefarm.backend.common.requiredEnv
import software.medusa.codefarm.backend.common.requiredFileFromEnv
import software.medusa.codefarm.backend.worker.LlmSettings
import software.medusa.codefarm.backend.worker.WorkerStarter
import software.medusa.codefarm.backend.worker.gitHub

/** The port the Deployment's container exposes for probes and wake-ups. */
private const val port = 8080

/** The port the sandboxes' daemons dial, as the worker's Service exposes it to them. */
private const val sandboxPort = 8081

/**
 * The worker in the cluster: the database's URL, the model's API key and the GitHub token are files
 * mounted from Secret Manager (never printed). The key's and the token's files are read again on
 * every use, so a new version reaches the worker without a restart. Tasks' sandboxes are pods in a
 * namespace of their own, running the sandbox image, and their daemons dial the worker's Service.
 */
fun main() {
  val databaseUrl = requiredFileFromEnv("CODEFARM_DATABASE_URL_FILE")
  val apiKeyFile = Path.of(requiredEnv("CODEFARM_LLM_API_KEY_FILE"))
  val gitHubTokenFile = Path.of(requiredEnv("CODEFARM_GITHUB_TOKEN_FILE"))
  val sandboxes =
      PodSandboxes(
          KubernetesClient.inCluster(),
          namespace = requiredEnv("CODEFARM_SANDBOX_NAMESPACE"),
          image = requiredEnv("CODEFARM_SANDBOX_IMAGE"),
          workerUrl = URI.create(requiredEnv("CODEFARM_SANDBOX_WORKER_URL")),
      )

  WorkerStarter.start(
          port = port,
          sandboxPort = sandboxPort,
          databaseUrl = databaseUrl,
          llm = LlmSettings(apiKey = { Files.readString(apiKeyFile).trim() }),
          codeHost = gitHub { Files.readString(gitHubTokenFile).trim() },
          sandboxProvider = { sandboxes },
      )
      .use { Thread.currentThread().join() }
}
