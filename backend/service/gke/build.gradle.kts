plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.micronaut.library)
  alias(libs.plugins.jib)

  application
}

// How the service is started in the cluster: what it needs, read from the Deployment's environment
dependencies { implementation(project(":backend:service:app")) }

application { mainClass = "software.medusa.codefarm.backend.service.gke.MainKt" }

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
    ports = listOf("8080", "8082")
    jvmFlags = listOf("-Dlogback.configurationFile=logback-json.xml")
  }
}
