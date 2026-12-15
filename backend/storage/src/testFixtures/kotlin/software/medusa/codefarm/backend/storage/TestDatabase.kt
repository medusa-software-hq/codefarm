package software.medusa.codefarm.backend.storage

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

/** A PostgreSQL the tests share, started once; each asks it for a database of its own. */
object TestDatabase {
  private val postgres by lazy { EmbeddedPostgres.start() }

  private val count = AtomicInteger()

  /** A new database, migrated. */
  fun create(): DataSource {
    val name = "test_${count.incrementAndGet()}"
    postgres.postgresDatabase.connection.use { connection ->
      connection.createStatement().use { it.execute("CREATE DATABASE $name") }
    }
    val dataSource = postgres.getDatabase("postgres", name)
    Database.migrate(dataSource)
    return dataSource
  }
}
