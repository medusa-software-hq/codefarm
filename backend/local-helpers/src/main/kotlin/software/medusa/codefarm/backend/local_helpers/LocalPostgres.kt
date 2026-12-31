package software.medusa.codefarm.backend.local_helpers

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import software.medusa.codefarm.backend.migration.migrateDatabase

/** A PostgreSQL on this machine, started when first needed, and stopped with the process. */
object LocalPostgres {
  private val embeddedPostgres by lazy { EmbeddedPostgres.start() }

  private val databaseCount = AtomicInteger()

  /** A new database with the current schema, and nothing in it. */
  fun createDatabase(): DataSource {
    val name = "codefarm_${databaseCount.incrementAndGet()}"
    embeddedPostgres.postgresDatabase.connection.use { connection ->
      connection.createStatement().use { it.execute("CREATE DATABASE $name") }
    }
    return embeddedPostgres.getDatabase("postgres", name).also(::migrateDatabase)
  }
}
