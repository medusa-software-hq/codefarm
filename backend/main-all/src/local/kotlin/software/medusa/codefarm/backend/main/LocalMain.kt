package software.medusa.codefarm.backend.main

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import software.medusa.codefarm.backend.api.fixedCallerSource
import software.medusa.codefarm.backend.storage.Database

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
  runAll(dataSource, fixedCallerSource(caller))
}
