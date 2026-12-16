package software.medusa.codefarm.backend.main

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.nio.file.Path
import kotlin.io.path.createDirectories
import software.medusa.codefarm.backend.api.fixedCallerSource
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.worker.WorkerSettings
import software.medusa.codefarm.backend.worker.github.GitHub
import software.medusa.codefarm.backend.worker.workspace.LocalWorkspaces
import software.medusa.codefarm.backend.worker.workspace.SpritesSettings
import software.medusa.codefarm.backend.worker.workspace.SpritesWorkspaces

/**
 * Codefarm on a developer's machine: over `CODEFARM_DATABASE_URL` if it's set, or else a fresh
 * embedded PostgreSQL, migrated; with `CODEFARM_LOCAL_CALLER` (or `dev@localhost`) as the one
 * caller, as there is no IAP.
 */
fun main() {
  val dataSource =
      databaseUrl()?.let(::connect)
          ?: EmbeddedPostgres.start().postgresDatabase.also { Database.migrate(it) }
  val caller = System.getenv("CODEFARM_LOCAL_CALLER")?.takeIf { it.isNotBlank() } ?: "dev@localhost"
  runAll(dataSource, fixedCallerSource(caller), localWorkerSettings())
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
