plugins {
  // Allow automatic download of JDKs
  id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "codefarm"

include(
    // Words every module may use, like the log context's keys
    ":backend:core",
    // What production entry points need on Google Cloud: logs Cloud Logging reads
    ":backend:gcp-support",
    // The API and the primary image, which runs it on Google Cloud
    ":backend:api",
    // The backend in one process, for a developer's machine
    ":backend:local-stack",
)
