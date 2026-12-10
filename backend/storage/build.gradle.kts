plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.ksp)
  alias(libs.plugins.micronaut.library)
  `java-test-fixtures`
}

// Where the data lives: the stores, the schema and its migrations, shared by the service and the
// worker
dependencies {
  api("io.micronaut.serde:micronaut-serde-jackson")
  api("com.zaxxer:HikariCP")
  implementation("org.flywaydb:flyway-core")
  implementation("org.flywaydb:flyway-database-postgresql")
  runtimeOnly("org.postgresql:postgresql")

  testImplementation(libs.kotlin.test)

  // A real PostgreSQL for the tests that use a database, run from binaries rather than a container
  testFixturesApi(libs.embedded.postgres)
  testFixturesApi(platform(libs.embedded.postgres.binaries.bom))
}

micronaut {
  testRuntime("junit5")
  processing {
    incremental(true)
    annotations("software.medusa.codefarm.*")
  }
}
