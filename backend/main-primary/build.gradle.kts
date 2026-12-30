plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.jib)

  application
}

// The primary image: the API
dependencies {
  implementation(project(":backend:gcp-support"))
  implementation(project(":backend:web-api"))
}

application { mainClass = "software.medusa.codefarm.backend.main_primary.MainKt" }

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
