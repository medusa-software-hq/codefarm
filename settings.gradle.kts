plugins {
  // Allow automatic download of JDKs
  id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "codefarm"

include(
    // What the deployables share: their logging, and their settings from the environment
    ":backend:common",
    // The service answers the API; `app` is what it does, `gke` how it's started in the cluster,
    // as an image of its own
    ":backend:service:app",
    ":backend:service:gke",
)
