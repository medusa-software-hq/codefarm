plugins { alias(libs.plugins.kotlin.jvm) }

// Hints that something changed, which carry no data and may be lost or repeated: the herald and
// lookout for readers, and the bell that wakes the worker; in one process, or across processes
// through Postgres
dependencies {
  api(project(":backend:core"))
  api(libs.kotlinx.coroutines.core)
  implementation(libs.postgresql)
  implementation(libs.slf4j.api)

  testImplementation(libs.kotlin.test)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(testFixtures(project(":backend:storage")))
}
