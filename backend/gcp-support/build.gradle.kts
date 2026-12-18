plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

// What the production entry points need to run on Google Cloud: logs Cloud Logging reads, secrets
// from Secret Manager, and the database the cluster names. Only they depend on it, so nothing else
// knows where it runs
dependencies {
  api(project(":backend:core"))
  api(libs.kotlinx.serialization.json)
  api(libs.logback.classic)

  testImplementation(libs.kotlin.test)
}
