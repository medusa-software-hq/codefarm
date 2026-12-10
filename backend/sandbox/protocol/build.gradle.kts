plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.ksp)
  alias(libs.plugins.micronaut.library)
}

// What the sandbox's daemon and the worker say to each other: the commands the daemon runs, what
// it answers, and where it asks
dependencies { api("io.micronaut.serde:micronaut-serde-jackson") }

micronaut {
  processing {
    incremental(true)
    annotations("software.medusa.codefarm.*")
  }
}
