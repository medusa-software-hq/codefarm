package software.medusa.codefarm.backend.storage

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.net.URI
import java.net.URLDecoder
import java.time.Duration
import javax.sql.DataSource
import org.flywaydb.core.Flyway

/** The URL can't be read as a database's. */
class DatabaseUrlException(message: String) : RuntimeException(message)

/** A JDBC URL with the credentials taken out of it. */
data class JdbcTarget(val url: String, val user: String?, val password: String?)

private const val defaultPort = 5432

/** Reads a `postgresql://` URL, as Neon gives it, or a JDBC one as it is. */
fun jdbcTargetOf(url: String): JdbcTarget {
  if (url.startsWith("jdbc:")) return JdbcTarget(url, null, null)

  val uri = URI.create(url)
  if (uri.scheme !in setOf("postgres", "postgresql") || uri.host == null) {
    throw DatabaseUrlException("The database URL isn't a postgresql:// one")
  }

  val (user, password) =
      uri.rawUserInfo?.split(":", limit = 2)?.map { URLDecoder.decode(it, Charsets.UTF_8) }
          ?: listOf(null, null)
  val port = if (uri.port == -1) defaultPort else uri.port
  val query = uri.rawQuery?.let { "?$it" }.orEmpty()

  return JdbcTarget("jdbc:postgresql://${uri.host}:$port${uri.rawPath}$query", user, password)
}

/** Idle connections close soon, so that Neon can suspend the database while nobody uses it. */
private val poolIdleTimeout = Duration.ofSeconds(30)

private val poolMaxLifetime = Duration.ofMinutes(5)

/** Long enough for Neon to wake a suspended database. */
private val poolConnectionTimeout = Duration.ofSeconds(30)

private const val maxConnections = 5

/** The database the conversations are kept in. */
data object Database {
  /**
   * A pool of connections to the database at [url], as Neon gives it
   * (`postgresql://user:password@host/database?sslmode=require`) or as JDBC names it. Opens none
   * until one is needed, and keeps none open while idle.
   */
  fun connect(url: String): HikariDataSource {
    val target = jdbcTargetOf(url)

    return HikariDataSource(
        HikariConfig().apply {
          jdbcUrl = target.url
          username = target.user
          password = target.password
          maximumPoolSize = maxConnections
          minimumIdle = 0
          idleTimeout = poolIdleTimeout.toMillis()
          maxLifetime = poolMaxLifetime.toMillis()
          connectionTimeout = poolConnectionTimeout.toMillis()
          poolName = "database"
        }
    )
  }

  /**
   * Brings the schema up to date. The service does, as it starts, before it listens; Flyway's lock
   * lets one instance at a time.
   */
  fun migrate(dataSource: DataSource) {
    Flyway.configure().dataSource(dataSource).load().migrate()
  }
}
