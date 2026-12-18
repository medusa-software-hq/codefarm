plugins {
  alias(libs.plugins.kotlin.jvm)

  application
}

// Everything in one process, for a developer's machine: the API and the worker, over an embedded
// PostgreSQL unless CODEFARM_DATABASE_URL names one, with a fixed caller. It never runs in the
// cluster, so it knows nothing of Google Cloud
dependencies {
  implementation(project(":backend:storage"))
  implementation(project(":backend:channel"))
  implementation(project(":backend:domain-logic"))
  implementation(project(":backend:web-api"))
  implementation(project(":backend:worker"))
  implementation(libs.logback.classic)
  implementation(libs.embedded.postgres)
  implementation(platform(libs.embedded.postgres.binaries.bom))

  testImplementation(libs.kotlin.test)
}

application { mainClass = "software.medusa.codefarm.backend.local_stack.LocalMainKt" }

tasks.register<JavaExec>("runLocal") {
  description = "Runs Codefarm locally on port 8080"
  group = "application"
  classpath = sourceSets.main.get().runtimeClasspath
  mainClass = application.mainClass
}
