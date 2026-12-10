plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.micronaut.library)
}

// The daemon in each task's sandbox: it dials out to the worker and runs the commands it's sent,
// and the starter that brings it up
dependencies {
  api(project(":backend:common"))
  api(project(":backend:sandbox:protocol"))

  testImplementation(libs.kotlin.test)
}

micronaut { testRuntime("junit5") }
