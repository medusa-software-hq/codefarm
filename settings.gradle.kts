plugins {
  // Allow automatic download of JDKs
  id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "codefarm"

include(
    // Logging and settings from the environment, shared by every entry point
    ":backend:common",
    // Vocabulary every module may use: IDs, states, verdicts, job descriptions, run items
    ":backend:core",
    // The database, its migrations and the stores; the only module that knows jOOQ
    ":backend:storage",
    // Hints that something changed: the change herald and lookout, and the job bell
    ":backend:channel",
    // Transactions, rules, typed outcomes, and dumps assembled from stored records
    ":backend:service",
    // HTTP: authentication, requests and responses, outcomes mapped to status codes
    ":backend:api",
    // Background work: the dispatcher that claims jobs, and the handlers that do them
    ":backend:worker",
    // The API and the worker in one process, as one image
    ":backend:main-all",
)
