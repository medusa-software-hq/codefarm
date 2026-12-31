plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

// What any project's production entry points need on Google Cloud, knowing nothing of Codefarm
dependencies {
  implementation(platform(libs.google.cloud.bom))
  implementation(libs.google.cloud.pubsub)
  implementation(libs.google.cloud.secretmanager)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  api(libs.logback.classic)

  testImplementation(project(":backend:core"))
  testImplementation(platform(libs.google.cloud.bom))
  testImplementation(libs.grpc.google.cloud.pubsub)
  testImplementation(libs.kotlin.test)
}
