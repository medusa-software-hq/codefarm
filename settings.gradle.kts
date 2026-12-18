plugins {
  // Allow automatic download of JDKs
  id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "codefarm"

include(
    // Vocabulary every module may use: IDs, states, verdicts, job descriptions, run items
    ":backend:core",
    // What the production entry points need on Google Cloud: Cloud Logging, Secret Manager, the
    // cluster's database
    ":backend:gcp-support",
    // The database, its migrations and the stores; the only module that knows jOOQ
    ":backend:storage",
    // Hints that something changed: the change herald and lookout, and the job bell, in one
    // process or across processes through Postgres
    ":backend:channel",
    // Transactions, rules, typed outcomes, and dumps assembled from stored records
    ":backend:domain-logic",
    // HTTP for the frontend: authentication, requests and responses, outcomes mapped to status codes
    ":backend:web-api",
    // Background work: the dispatcher that claims jobs, and the handlers that do them
    ":backend:worker",
    // The primary image: the API, and the migration
    ":backend:main-primary",
    // The worker image
    ":backend:main-worker",
    // Everything in one process, for a developer's machine
    ":backend:local-stack",
)
