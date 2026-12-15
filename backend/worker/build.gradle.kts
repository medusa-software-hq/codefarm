plugins { alias(libs.plugins.kotlin.jvm) }

// Background work: one dispatcher claims jobs and hands each to its handler, keeping its lease
dependencies {
  api(project(":backend:service"))
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.coroutines.slf4j)
  implementation(libs.slf4j.api)

  testImplementation(libs.kotlin.test)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(testFixtures(project(":backend:storage")))
}
