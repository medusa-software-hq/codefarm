plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

// What every entry point uses: logs Cloud Logging reads, and settings from the environment or
// Secret Manager
dependencies {
  api(libs.kotlinx.serialization.json)
  api(libs.logback.classic)

  testImplementation(libs.kotlin.test)
}
