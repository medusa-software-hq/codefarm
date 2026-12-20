plugins { alias(libs.plugins.kotlin.jvm) }

// Hints that something changed, which carry no data and may be lost or repeated: the herald and
// lookout for readers, and the bell that wakes the worker. In one process they live in memory;
// across processes, gcp-support carries them over Pub/Sub
dependencies {
  api(project(":backend:core"))
  api(libs.kotlinx.coroutines.core)

  testImplementation(libs.kotlin.test)
  testImplementation(libs.kotlinx.coroutines.test)
}
