plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.jib)

  application
}

// Background work, with no HTTP server; and its image, which runs it on Google Cloud
dependencies {
  api(project(":backend:core"))
  implementation(project(":backend:gcp-support"))
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.slf4j.api)

  testImplementation(project(":backend:local-helpers"))
  testImplementation(libs.kotlin.test)
}

application { mainClass = "software.medusa.codefarm.backend.worker.gcp.MainKt" }

jib {
  // Its name locally; publishing names where it goes, with -PworkerImage
  to { image = providers.gradleProperty("workerImage").getOrElse("worker") }
  container { mainClass = application.mainClass.get() }
}
