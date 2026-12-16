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

/** A developer's database, as `CODEFARM_DATABASE_URL` names it; null if it's not set. */
fun databaseUrl(): String? = System.getenv("CODEFARM_DATABASE_URL")?.takeIf { it.isNotBlank() }

private fun requiredEnv(name: String): String =
    checkNotNull(System.getenv(name)?.takeIf { it.isNotBlank() }) { "$name isn't set" }

/**
 * The database in the cluster: its host, database and role are plain configuration, from
 * `CODEFARM_DATABASE_HOST`, `CODEFARM_DATABASE_NAME` and `CODEFARM_DATABASE_USER`; only the role's
 * password is secret, the `database-password` secret of the project `CODEFARM_SECRETS_PROJECT`
 * names.
 */
fun clusterDatabaseConnection(): DatabaseConnection =
    DatabaseConnection(
        "jdbc:postgresql://${requiredEnv("CODEFARM_DATABASE_HOST")}/" +
            "${requiredEnv("CODEFARM_DATABASE_NAME")}?sslmode=require",
        requiredEnv("CODEFARM_DATABASE_USER"),
        GoogleSecrets(requiredEnv("CODEFARM_SECRETS_PROJECT")).read("database-password"),
    )
