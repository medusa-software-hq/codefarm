plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

// Transactions, rules, typed outcomes, and dumps assembled from stored records. Storage is an
// implementation detail, so the API and the worker can't even name a Transaction
dependencies {
  api(project(":backend:core"))
  api(project(":backend:channel"))
  implementation(project(":backend:storage"))

  testImplementation(libs.kotlin.test)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(testFixtures(project(":backend:storage")))
}
