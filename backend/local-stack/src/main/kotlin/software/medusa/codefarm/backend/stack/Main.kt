package software.medusa.codefarm.backend.stack

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import software.medusa.codefarm.backend.common.requiredEnv
import software.medusa.codefarm.backend.worker.LlmSettings
import software.medusa.codefarm.backend.worker.gitHub

/** Where the frontend's dev server forwards the API. */
private const val servicePort = 8080

/** Where programs call the API with keys, made in the frontend, as at the API's host. */
private const val apiPort = 8082

/**
 * The stack on this machine, on a database of its own, started afresh each time, the model named by
 * `CODEFARM_LLM_*` (the key is required, the base URL and model optional), and GitHub reached with
 * `CODEFARM_GITHUB_TOKEN`, which pushes and opens pull requests for real.
 */
fun main() {
  val apiKey = requiredEnv("CODEFARM_LLM_API_KEY")
  val gitHubToken = requiredEnv("CODEFARM_GITHUB_TOKEN")
  val defaults = LlmSettings(apiKey = { apiKey })
  val llm =
      defaults.copy(
          baseUrl = System.getenv("CODEFARM_LLM_BASE_URL") ?: defaults.baseUrl,
          model = System.getenv("CODEFARM_LLM_MODEL") ?: defaults.model,
      )

  EmbeddedPostgres.start().use { postgres ->
    StackStarter.start(
            postgres.getJdbcUrl("postgres", "postgres"),
            llm,
            gitHub { gitHubToken },
            servicePort,
            apiPort,
        )
        .use {
          println("Codefarm's service is listening on ${it.service.port}")
          println("Programs call its API with keys on ${it.service.apiPort}")
          Thread.currentThread().join()
        }
  }
}
