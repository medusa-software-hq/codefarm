plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

// What the production entry points need to run on Google Cloud, through Google's own clients:
// logs Cloud Logging reads, secrets from Secret Manager, the cluster's database, and the signals
// between processes over Pub/Sub. Only they depend on it, so nothing else knows where it runs
dependencies {
  api(project(":backend:core"))
  api(project(":backend:channel"))
  api(libs.kotlinx.serialization.json)
  api(libs.logback.classic)
  implementation(platform(libs.google.cloud.bom))
  implementation(libs.google.cloud.pubsub)
  implementation(libs.google.cloud.secretmanager)

  testImplementation(libs.kotlin.test)
}
