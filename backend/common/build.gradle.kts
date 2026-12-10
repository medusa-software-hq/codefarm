plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.ksp)
  alias(libs.plugins.micronaut.library)
}

// What the service and the worker both use: logs Cloud Logging reads, and the health check their
// probes ask
dependencies {
  api("io.micronaut:micronaut-http")
  implementation("io.micronaut.serde:micronaut-serde-jackson")
  api("ch.qos.logback:logback-classic")

  testImplementation("io.micronaut:micronaut-http-server-netty")
  testImplementation("io.micronaut:micronaut-http-client")
  testImplementation(libs.kotlin.test)
}

micronaut {
  testRuntime("junit5")
  processing {
    incremental(true)
    annotations("software.medusa.codefarm.*")
  }
}
