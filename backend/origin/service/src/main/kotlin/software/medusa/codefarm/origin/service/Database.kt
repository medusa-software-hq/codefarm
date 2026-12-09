package software.medusa.codefarm.origin.service

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.ConfigurationProperties
import io.micronaut.context.annotation.Factory
import jakarta.inject.Singleton
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import org.flywaydb.core.Flyway

/**
 * Where the conversations are kept: a PostgreSQL database, named by a URL as Neon gives it,
 * `postgresql://user:password@host/database?sslmode=require`. The URL is given either directly, as
 * locally, or as a file the cluster mounts from Secret Manager.
 */
@ConfigurationProperties("codefarm.database")
class DatabaseConfiguration {
  var url: String? = null

  var urlFile: String? = null

  /** The most connections the pool opens. */
  var maxConnections: Int = 5
}

/** The configured URL can't be read as a database's. */
class DatabaseNotConfiguredException(message: String) : RuntimeException(message)

/** A JDBC URL with the credentials taken out of it. */
data class JdbcTarget(val url: String, val user: String?, val password: String?)

private const val defaultPort = 5432

/** Reads a `postgresql://` URL, as Neon gives it, or a JDBC one as it is. */
fun jdbcTargetOf(url: String): JdbcTarget {
  if (url.startsWith("jdbc:")) return JdbcTarget(url, null, null)

  val uri = URI.create(url)
  if (uri.scheme !in setOf("postgres", "postgresql") || uri.host == null) {
    throw DatabaseNotConfiguredException("The database URL isn't a postgresql:// one")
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

@Factory
class DatabaseFactory {
  /** The pool of connections to the database, migrated to the schema this code expects. */
  @Singleton
  @Bean(preDestroy = "close")
  fun dataSource(configuration: DatabaseConfiguration): HikariDataSource {
    val url =
        configuration.urlFile?.let { Files.readString(Path.of(it)).trim() }
            ?: configuration.url
            ?: throw DatabaseNotConfiguredException("No database URL is configured")
    val target = jdbcTargetOf(url)

    val config =
        HikariConfig().apply {
          jdbcUrl = target.url
          username = target.user
          password = target.password
          maximumPoolSize = configuration.maxConnections
          minimumIdle = 0
          idleTimeout = poolIdleTimeout.toMillis()
          maxLifetime = poolMaxLifetime.toMillis()
          connectionTimeout = poolConnectionTimeout.toMillis()
          poolName = "database"
        }

    val dataSource = HikariDataSource(config)

    // Both the service and the worker migrate; Flyway's lock lets one at a time
    Flyway.configure().dataSource(dataSource).load().migrate()

    return dataSource
  }
}
