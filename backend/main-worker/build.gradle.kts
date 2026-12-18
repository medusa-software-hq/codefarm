plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.jib)

  application
}

// The worker image: the dispatcher and the agents, which alone hold the model's, GitHub's and
// Sprites' keys. It serves no HTTP
dependencies {
  implementation(project(":backend:gcp-support"))
  implementation(project(":backend:storage"))
  implementation(project(":backend:channel"))
  implementation(project(":backend:domain-logic"))
  implementation(project(":backend:worker"))
}

application { mainClass = "software.medusa.codefarm.backend.main.worker.MainKt" }

jib {
  from {
    // Pinned by digest, so the same sources always give the same image
    image =
        "eclipse-temurin:25-jre@sha256:fcd7fd7b387f94bb2ac461478a7436ad8e349924c374ea8313919624dceae636"
  }
  // Its name locally; publishing names where it goes, with -PworkerImage
  to { image = providers.gradleProperty("workerImage").getOrElse("worker") }
  container {
    mainClass = application.mainClass.get()
    jvmFlags = listOf("-Dlogback.configurationFile=logback-json.xml")
  }
}
