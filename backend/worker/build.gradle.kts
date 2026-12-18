plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

// Background work: the dispatcher that claims jobs, and the handlers that do them, with the model,
// the workspaces agents work in, and GitHub
dependencies {
  api(project(":backend:domain-logic"))
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.coroutines.slf4j)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.slf4j.api)
  implementation(libs.jgit)

  testImplementation(libs.kotlin.test)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(testFixtures(project(":backend:storage")))
}
