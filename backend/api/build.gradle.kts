plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

// HTTP: who calls, requests and responses, and the services' outcomes mapped to status codes
dependencies {
  api(project(":backend:service"))
  implementation(project(":backend:common"))
  implementation(libs.ktor.server.core)
  implementation(libs.ktor.server.netty)
  implementation(libs.ktor.server.content.negotiation)
  implementation(libs.ktor.serialization.kotlinx.json)
  implementation(libs.kotlinx.coroutines.slf4j)

  testImplementation(libs.kotlin.test)
  testImplementation(libs.ktor.server.test.host)
  testImplementation(libs.ktor.client.content.negotiation)
  testImplementation(testFixtures(project(":backend:storage")))
}
