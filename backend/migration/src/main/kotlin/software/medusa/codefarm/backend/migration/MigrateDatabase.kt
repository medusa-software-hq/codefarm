package software.medusa.codefarm.backend.migration

import javax.sql.DataSource
import org.flywaydb.core.Flyway

/** Brings the database's schema up to date, by running the migrations it hasn't had yet. */
fun migrateDatabase(dataSource: DataSource) {
  Flyway.configure().dataSource(dataSource).load().migrate()
}
