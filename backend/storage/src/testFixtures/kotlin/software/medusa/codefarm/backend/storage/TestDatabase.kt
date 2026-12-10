package software.medusa.codefarm.backend.storage

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.util.concurrent.atomic.AtomicInteger

/** A PostgreSQL the tests share, started once; each asks it for a database of its own. */
object TestDatabase {
  private val postgres by lazy { EmbeddedPostgres.start() }

  private val count = AtomicInteger()

  /** The URL of a new, empty database. */
  fun create(): String {
    val name = "test_${count.incrementAndGet()}"
    postgres.postgresDatabase.connection.use { connection ->
      connection.createStatement().use { it.execute("CREATE DATABASE $name") }
    }
    return postgres.getJdbcUrl("postgres", name)
  }
}
