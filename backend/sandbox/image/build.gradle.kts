plugins {
  alias(libs.plugins.kotlin.jvm)
  application
}

// The base Codefarm image every task's sandbox runs: the daemon, started as the sandbox's pod sets
// it up, and the tools agents work with. Built by its Dockerfile, from what `installDist` puts in
// build/install
dependencies { implementation(project(":backend:sandbox:app")) }

application { mainClass = "software.medusa.codefarm.backend.sandbox.image.MainKt" }
