plugins { alias(libs.plugins.kotlin.jvm) }

// The database's migrations and Flyway, which runs them. The tests alone use core, to compare its
// schema.sql with what the migrations make
dependencies {
  implementation(libs.flyway.core)
  implementation(libs.flyway.postgresql)
  runtimeOnly(libs.postgresql)

  testImplementation(project(":backend:core"))
  testImplementation(libs.embedded.postgres)
  testImplementation(platform(libs.embedded.postgres.binaries.bom))
  testImplementation(libs.kotlin.test)
}
