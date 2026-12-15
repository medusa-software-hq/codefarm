plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

// Words that have no layer's shape: IDs, states, verdicts, job descriptions and run items, which
// every module may use
dependencies {
  api(libs.kotlinx.serialization.json)

  testImplementation(libs.kotlin.test)
}
