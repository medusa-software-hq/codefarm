plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.jib)

  application
}

// HTTP: who the user is, requests and responses; and its image, which runs it on Google Cloud
dependencies {
  api(project(":backend:core"))
  implementation(project(":backend:gcp-support"))
  api(libs.ktor.server.core)
  implementation(libs.ktor.server.auth)
  implementation(libs.ktor.server.auth.jwt)
  implementation(libs.ktor.server.cio)
  implementation(libs.ktor.server.content.negotiation)
  implementation(libs.ktor.serialization.kotlinx.json)
  implementation(libs.kotlinx.coroutines.slf4j)

  testImplementation(project(":backend:local-helpers"))
  testImplementation(libs.kotlin.test)
  testImplementation(libs.ktor.server.test.host)
}

application { mainClass = "software.medusa.codefarm.backend.api.gcp.MainKt" }

jib {
  // Its name locally; publishing names where it goes, with -PapiImage
  to { image = providers.gradleProperty("apiImage").getOrElse("api") }
  container {
    mainClass = application.mainClass.get()
    ports = listOf("8080")
  }
}
