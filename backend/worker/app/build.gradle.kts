plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.ksp)
  alias(libs.plugins.micronaut.library)
  `java-test-fixtures`
}

// The worker: the agent, its tools and the model's client, the loop that runs it on the tasks'
// jobs,
// the end the sandboxes' daemons dial, Git and GitHub, and the starter that brings it up. No
// Micronaut application: it answers only its probes, the service's wake-ups and the daemons, with
// the JDK's own HTTP server.
dependencies {
  api(project(":backend:common"))
  api(project(":backend:storage"))
  api(project(":backend:sandbox:protocol"))
  implementation(libs.jgit)

  testImplementation(testFixtures(project(":backend:storage")))
  testImplementation(project(":backend:sandbox:app"))
  testImplementation(libs.kotlin.test)

  // Repositories of the tests' own, as a code host keeps them
  testFixturesImplementation(libs.jgit)
}

micronaut {
  testRuntime("junit5")
  processing {
    incremental(true)
    annotations("software.medusa.codefarm.*")
  }
}
