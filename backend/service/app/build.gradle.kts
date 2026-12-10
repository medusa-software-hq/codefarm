plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.ksp)
  alias(libs.plugins.micronaut.library)
}

// The service: the API's controllers over the storage, and the starter that brings it up
dependencies {
  api(project(":backend:common"))
  api(project(":backend:storage"))

  implementation("io.micronaut:micronaut-context-propagation")
  implementation("io.micronaut:micronaut-http-server-netty")
  implementation("io.micronaut.kotlin:micronaut-kotlin-runtime")

  testImplementation(testFixtures(project(":backend:storage")))
  testImplementation("io.micronaut:micronaut-http-client")
  testImplementation(libs.kotlin.test)
}

micronaut {
  runtime("netty")
  testRuntime("junit5")
  processing {
    incremental(true)
    annotations("software.medusa.codefarm.*")
  }
}
