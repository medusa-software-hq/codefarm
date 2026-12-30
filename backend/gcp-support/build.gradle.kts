plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

// What the production entry point needs to run on Google Cloud: logs Cloud Logging reads. Only it
// depends on this, so nothing else knows where it runs
dependencies {
  implementation(project(":backend:core"))
  implementation(libs.kotlinx.serialization.json)
  api(libs.logback.classic)

  testImplementation(libs.kotlin.test)
}
