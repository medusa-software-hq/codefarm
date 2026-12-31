package software.medusa.codefarm.backend.core.storage

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import javax.sql.DataSource
import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.impl.DSL

/** Where a PostgreSQL database is, and as whom to connect. */
data class DatabaseConnection(val jdbcUrl: String, val user: String?, val password: String?) {
  override fun toString() = "DatabaseConnection($jdbcUrl, $user)"
}

private const val idleTimeoutMillis = 60_000L
private const val poolSize = 10

/** A pool of connections to the database, opened as they're needed. */
fun openConnectionPool(databaseConnection: DatabaseConnection): HikariDataSource =
    HikariDataSource(
        HikariConfig().apply {
          jdbcUrl = databaseConnection.jdbcUrl
          username = databaseConnection.user
          password = databaseConnection.password
          // Neon suspends after five minutes without a query. Idle connections don't stop it, but
          // it cuts them, so none are kept for long
          minimumIdle = 0
          idleTimeout = idleTimeoutMillis
          maximumPoolSize = poolSize
        }
    )

/** The PostgreSQL that holds the domain's records. */
internal class Database(dataSource: DataSource) {
  private val dslContext = DSL.using(dataSource, SQLDialect.POSTGRES)

  /** Runs [block] in a transaction, which is committed unless it throws. */
  fun <Result> transaction(block: (DSLContext) -> Result): Result =
      dslContext.transactionResult { configuration ->
        block(configuration.dsl())
      }
}
