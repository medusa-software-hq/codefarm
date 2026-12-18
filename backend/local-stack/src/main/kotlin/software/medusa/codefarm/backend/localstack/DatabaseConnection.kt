package software.medusa.codefarm.backend.localstack

import java.net.URI
import java.net.URLDecoder
import java.sql.Connection
import java.sql.DriverManager

/** Where a developer's database is, and as whom to connect. */
data class DatabaseConnection(val jdbcUrl: String, val user: String?, val password: String?) {
  /** A connection of its own, outside any pool. */
  fun open(): Connection = DriverManager.getConnection(jdbcUrl, user, password)
}

/**
 * A connection string as Neon gives it
 * (`postgresql://user:password@host/database?sslmode=require`), or a JDBC URL as it is.
 */
fun databaseConnectionOf(url: String): DatabaseConnection {
  if (url.startsWith("jdbc:")) return DatabaseConnection(url, null, null)

  val uri = URI(url)
  require(uri.scheme == "postgresql" || uri.scheme == "postgres") { "Not a PostgreSQL URL" }
  val (user, password) =
      uri.rawUserInfo?.split(':', limit = 2)?.map { URLDecoder.decode(it, Charsets.UTF_8) }
          ?: listOf(null, null)
  val port = if (uri.port == -1) "" else ":${uri.port}"
  val query = uri.rawQuery?.let { "?$it" } ?: ""
  return DatabaseConnection(
      "jdbc:postgresql://${uri.host}$port${uri.rawPath}$query",
      user,
      password,
  )
}

/** A developer's database, as `CODEFARM_DATABASE_URL` names it; null if it's not set. */
fun databaseUrl(): String? = System.getenv("CODEFARM_DATABASE_URL")?.takeIf { it.isNotBlank() }
