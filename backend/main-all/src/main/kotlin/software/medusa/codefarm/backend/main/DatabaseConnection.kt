package software.medusa.codefarm.backend.main

import java.net.URI
import java.net.URLDecoder
import software.medusa.codefarm.backend.common.GoogleSecrets

/** Where the database is, and as whom to connect. */
data class DatabaseConnection(val jdbcUrl: String, val user: String?, val password: String?)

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

/**
 * The database's URL: `CODEFARM_DATABASE_URL` locally, or the `database-url` secret of the project
 * that `CODEFARM_SECRETS_PROJECT` names, in the cluster; null if neither is set.
 */
fun databaseUrl(): String? =
    System.getenv("CODEFARM_DATABASE_URL")?.takeIf { it.isNotBlank() }
        ?: System.getenv("CODEFARM_SECRETS_PROJECT")
            ?.takeIf { it.isNotBlank() }
            ?.let { GoogleSecrets(it).read("database-url") }
