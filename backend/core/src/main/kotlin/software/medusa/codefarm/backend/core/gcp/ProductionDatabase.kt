package software.medusa.codefarm.backend.core.gcp

import software.medusa.codefarm.backend.core.storage.DatabaseConnection
import software.medusa.codefarm.backend.gcp_support.SecretReader
import software.medusa.codefarm.backend.gcp_support.requiredEnvironmentVariable

/**
 * The database of the project `GOOGLE_CLOUD_PROJECT`. Where it is and as whom to connect are plain
 * configuration, in `CODEFARM_DATABASE_HOST`, `CODEFARM_DATABASE_NAME` and
 * `CODEFARM_DATABASE_USER`. Only the password is secret, the project's `database-password`.
 */
fun productionDatabaseConnection(): DatabaseConnection {
  val host = requiredEnvironmentVariable("CODEFARM_DATABASE_HOST")
  val name = requiredEnvironmentVariable("CODEFARM_DATABASE_NAME")
  return DatabaseConnection(
      jdbcUrl = "jdbc:postgresql://$host/$name?sslmode=require",
      user = requiredEnvironmentVariable("CODEFARM_DATABASE_USER"),
      password =
          SecretReader(requiredEnvironmentVariable("GOOGLE_CLOUD_PROJECT"))
              .read("database-password"),
  )
}
