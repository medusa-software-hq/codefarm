plugins { alias(libs.plugins.kotlin.jvm) }

// Local stand-ins for what Google Cloud and Neon give production, for tests and the local stack.
// Never in an image
dependencies {
  implementation(project(":backend:migration"))
  implementation(libs.embedded.postgres)
  implementation(platform(libs.embedded.postgres.binaries.bom))
}
