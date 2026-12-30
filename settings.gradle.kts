plugins {
  // Allow automatic download of JDKs
  id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "codefarm"

include(
    // Words every module may use, like the log context's keys
    ":backend:core",
    // What the production entry point needs on Google Cloud: logs Cloud Logging reads
    ":backend:gcp-support",
    // HTTP for the frontend: authentication, requests and responses
    ":backend:web-api",
    // The primary image: the API
    ":backend:main-primary",
    // The backend in one process, for a developer's machine
    ":backend:local-stack",
)
