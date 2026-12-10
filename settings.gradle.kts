plugins {
  // Allow automatic download of JDKs
  id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "codefarm"

include(
    // What both deployables use: their logging, and their settings from the environment
    ":backend:common",
    // Where the data lives: the stores, the schema and its migrations
    ":backend:storage",
    // The service answers the API and queues jobs; `app` is what it does, `gke` how it's started
    // in the cluster, as an image of its own
    ":backend:service:app",
    ":backend:service:gke",
    // The worker runs the agent on the jobs; laid out as the service is
    ":backend:worker:app",
    ":backend:worker:gke",
    // Brings the service and the worker up on this machine, as the cluster runs them
    ":backend:local-stack",
)
