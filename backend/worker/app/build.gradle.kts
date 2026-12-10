plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.ksp)
  alias(libs.plugins.micronaut.library)
  `java-test-fixtures`
}

// The worker: the agent, its tools and the model's client, the loop that runs it on the jobs, and
// the starter that brings it up. No Micronaut application: it answers only its probes and the
// service's wake-ups, with the JDK's own HTTP server.
dependencies {
  api(project(":backend:common"))
  api(project(":backend:storage"))

  testImplementation(testFixtures(project(":backend:storage")))
  testImplementation(libs.kotlin.test)
}

micronaut {
  testRuntime("junit5")
  processing {
    incremental(true)
    annotations("software.medusa.codefarm.*")
  }
}
