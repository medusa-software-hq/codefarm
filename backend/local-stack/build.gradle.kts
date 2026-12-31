plugins {
  alias(libs.plugins.kotlin.jvm)

  application
}

// The backend in one process, for a developer's machine, with a fixed user. It never runs in the
// cluster, so it leaves the API's gcp package alone
dependencies {
  implementation(project(":backend:api"))
  implementation(project(":backend:core"))
  implementation(project(":backend:local-helpers"))
  implementation(libs.logback.classic)
}

application { mainClass = "software.medusa.codefarm.backend.local_stack.LocalMainKt" }

tasks.register<JavaExec>("runLocal") {
  description = "Runs Codefarm locally on port 8080"
  group = "application"
  classpath = sourceSets.main.get().runtimeClasspath
  mainClass = application.mainClass
}
