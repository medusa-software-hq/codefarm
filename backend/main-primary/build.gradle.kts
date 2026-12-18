plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.jib)

  application
}

// The primary image: the API, and the migration that runs before each new version. The worker is
// an image of its own, main-worker. Its explicit wiring decides what the process does
dependencies {
  implementation(project(":backend:gcp-support"))
  implementation(project(":backend:storage"))
  implementation(project(":backend:channel"))
  implementation(project(":backend:domain-logic"))
  implementation(project(":backend:web-api"))
}

application { mainClass = "software.medusa.codefarm.backend.main.primary.MainKt" }

jib {
  from {
    // Pinned by digest, so the same sources always give the same image
    image =
        "eclipse-temurin:25-jre@sha256:fcd7fd7b387f94bb2ac461478a7436ad8e349924c374ea8313919624dceae636"
  }
  // Its name locally; publishing names where it goes, with -PprimaryImage
  to { image = providers.gradleProperty("primaryImage").getOrElse("primary") }
  container {
    mainClass = application.mainClass.get()
    ports = listOf("8080")
    jvmFlags = listOf("-Dlogback.configurationFile=logback-json.xml")
  }
}
