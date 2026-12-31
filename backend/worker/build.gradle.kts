plugins { alias(libs.plugins.kotlin.jvm) }

// Background work, with no HTTP server
dependencies {
  api(project(":backend:core"))
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.slf4j.api)

  testImplementation(project(":backend:local-helpers"))
  testImplementation(libs.kotlin.test)
}
