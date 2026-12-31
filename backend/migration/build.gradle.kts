plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.jib)

  application
}

// The database's migrations and Flyway, which runs them; and an image that does so in production.
// The tests alone use core, to compare its schema.sql with what the migrations make
dependencies {
  implementation(project(":backend:gcp-support"))
  implementation(libs.flyway.core)
  implementation(libs.flyway.postgresql)
  implementation(libs.postgresql)
  implementation(libs.slf4j.api)

  testImplementation(project(":backend:core"))
  testImplementation(libs.embedded.postgres)
  testImplementation(platform(libs.embedded.postgres.binaries.bom))
  testImplementation(libs.kotlin.test)
}

application { mainClass = "software.medusa.codefarm.backend.migration.gcp.MainKt" }

jib {
  // Its name locally; publishing names where it goes, with -PmigrationImage
  to { image = providers.gradleProperty("migrationImage").getOrElse("migration") }
  container { mainClass = application.mainClass.get() }
}
