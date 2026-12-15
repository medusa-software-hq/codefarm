plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.jib)

  application
}

// The API and the worker in one process, as one image: how Codefarm runs on day 1. Its explicit
// wiring decides what the process does, with no role setting read at runtime
dependencies {
  implementation(project(":backend:common"))
  implementation(project(":backend:storage"))
  implementation(project(":backend:channel"))
  implementation(project(":backend:service"))
  implementation(project(":backend:api"))
  implementation(project(":backend:worker"))

  testImplementation(libs.kotlin.test)
}

application { mainClass = "software.medusa.codefarm.backend.main.MainKt" }

jib {
  from {
    // Pinned by digest, so the same sources always give the same image
    image =
        "eclipse-temurin:25-jre@sha256:fcd7fd7b387f94bb2ac461478a7436ad8e349924c374ea8313919624dceae636"
  }
  // Its name locally; publishing names where it goes
  to { image = "service" }
  container {
    mainClass = application.mainClass.get()
    ports = listOf("8080")
    jvmFlags = listOf("-Dlogback.configurationFile=logback-json.xml")
  }
}

// How it runs on a developer's machine, kept out of the image: with an embedded PostgreSQL unless
// CODEFARM_DATABASE_URL names one, and a fixed caller
val local: SourceSet by sourceSets.creating {
  compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
  runtimeClasspath += sourceSets.main.get().output + sourceSets.main.get().runtimeClasspath
}

dependencies {
  "localImplementation"(libs.embedded.postgres)
  "localImplementation"(platform(libs.embedded.postgres.binaries.bom))
}

tasks.register<JavaExec>("runLocal") {
  description = "Runs Codefarm locally on port 8080"
  group = "application"
  classpath = local.runtimeClasspath
  mainClass = "software.medusa.codefarm.backend.main.LocalMainKt"
}

tasks.named("check") { dependsOn(local.classesTaskName) }
