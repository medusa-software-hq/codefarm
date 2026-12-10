plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.micronaut.library)

  application
}

// Brings the service and the worker up on this machine, each as the cluster runs it, on a database
// of its own, with tasks' sandboxes in its own process; the stack tests call it over HTTP
dependencies {
  implementation(project(":backend:service:app"))
  implementation(project(":backend:worker:app"))
  implementation(project(":backend:sandbox:app"))
  implementation(libs.embedded.postgres)
  implementation(platform(libs.embedded.postgres.binaries.bom))

  testImplementation(testFixtures(project(":backend:storage")))
  testImplementation(testFixtures(project(":backend:worker:app")))
  testImplementation("io.micronaut:micronaut-http-client")
  testImplementation(libs.kotlin.test)
}

micronaut { testRuntime("junit5") }

application { mainClass = "software.medusa.codefarm.backend.stack.MainKt" }

// Interactive, with the model's key from the developer's environment
tasks.named<JavaExec>("run") { standardInput = System.`in` }
