package software.medusa.codefarm.backend.stack

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import software.medusa.codefarm.backend.common.requiredEnv
import software.medusa.codefarm.backend.worker.LlmSettings

/** Where the frontend's dev server forwards the API. */
private const val servicePort = 8080

/**
 * The stack on this machine, on a database of its own, started afresh each time, and the model
 * named by `CODEFARM_LLM_*`: the key is required, the base URL and model optional.
 */
fun main() {
  val apiKey = requiredEnv("CODEFARM_LLM_API_KEY")
  val defaults = LlmSettings(apiKey = { apiKey })
  val llm =
      defaults.copy(
          baseUrl = System.getenv("CODEFARM_LLM_BASE_URL") ?: defaults.baseUrl,
          model = System.getenv("CODEFARM_LLM_MODEL") ?: defaults.model,
      )

  EmbeddedPostgres.start().use { postgres ->
    StackStarter.start(postgres.getJdbcUrl("postgres", "postgres"), llm, servicePort).use {
      println("Codefarm's service is listening on ${it.service.port}")
      Thread.currentThread().join()
    }
  }
}
