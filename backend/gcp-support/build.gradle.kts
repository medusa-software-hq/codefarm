plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

// What production entry points need to run on Google Cloud: logs Cloud Logging reads
dependencies {
  implementation(libs.kotlinx.serialization.json)
  api(libs.logback.classic)

  testImplementation(project(":backend:core"))
  testImplementation(libs.kotlin.test)
}
