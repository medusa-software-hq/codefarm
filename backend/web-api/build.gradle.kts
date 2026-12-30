plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

// HTTP: who calls, requests and responses
dependencies {
  implementation(project(":backend:core"))
  api(libs.ktor.server.core)
  implementation(libs.ktor.server.cio)
  implementation(libs.ktor.server.content.negotiation)
  implementation(libs.ktor.serialization.kotlinx.json)
  implementation(libs.kotlinx.coroutines.slf4j)

  testImplementation(libs.kotlin.test)
  testImplementation(libs.ktor.server.test.host)
}
