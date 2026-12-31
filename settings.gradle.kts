plugins {
  // Allow automatic download of JDKs
  id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "codefarm"

include(
    // The domain, its storage, and what the API and the worker share
    ":backend:core",
    // Brings the database's schema up to date
    ":backend:migration",
    // What production entry points need on Google Cloud: logs Cloud Logging reads
    ":backend:gcp-support",
    // The API and its image, which runs it on Google Cloud
    ":backend:api",
    // Background work
    ":backend:worker",
    // Local stand-ins that tests and the local stack share, like a PostgreSQL; never in an image
    ":backend:local-helpers",
    // The API and the worker in one process, for a developer's machine
    ":backend:local-stack",
)
