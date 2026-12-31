package software.medusa.codefarm.backend.migration.gcp

import org.postgresql.ds.PGSimpleDataSource
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.gcp_support.SecretReader
import software.medusa.codefarm.backend.gcp_support.requiredEnvironmentVariable
import software.medusa.codefarm.backend.migration.migrateDatabase

private val logger = LoggerFactory.getLogger("software.medusa.codefarm.backend.migration.gcp.Main")

/**
 * Migrates the production database, then exits. It's told of the database as core's
 * `productionDatabaseConnection` is, which it can't use without having all of core in its image.
 */
fun main() {
  val projectId = requiredEnvironmentVariable("GOOGLE_CLOUD_PROJECT")
  val dataSource =
      PGSimpleDataSource().apply {
        serverNames = arrayOf(requiredEnvironmentVariable("CODEFARM_DATABASE_HOST"))
        databaseName = requiredEnvironmentVariable("CODEFARM_DATABASE_NAME")
        user = requiredEnvironmentVariable("CODEFARM_DATABASE_USER")
        password = SecretReader(projectId).read("database-password")
        sslMode = "require"
      }

  migrateDatabase(dataSource)
  logger.info("Migrated the database")
}
