plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

// The domain and its storage. Only this module knows jOOQ, whose generated code, under
// build/generated/jooq, stays in the queries
dependencies {
  implementation(project(":backend:gcp-support"))
  api(libs.hikari)
  implementation(libs.jooq)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.slf4j.api)
  runtimeOnly(libs.postgresql)

  testImplementation(project(":backend:local-helpers"))
  testImplementation(libs.kotlin.test)
}

// jOOQ's code is generated from a real PostgreSQL that schema.sql was run on, by a small program of
// its own source set
val codegen: SourceSet by sourceSets.creating

dependencies {
  "codegenImplementation"(libs.jooq.codegen)
  "codegenImplementation"(libs.embedded.postgres)
  "codegenImplementation"(platform(libs.embedded.postgres.binaries.bom))
  "codegenRuntimeOnly"(libs.postgresql)
}

val schemaFile = layout.projectDirectory.file("src/main/resources/schema.sql")
val generatedJooq = layout.buildDirectory.dir("generated/jooq")

val generateJooq by
    tasks.registering(JavaExec::class) {
      description = "Generates jOOQ's code from schema.sql, run on an embedded PostgreSQL"
      group = "build"
      classpath = codegen.runtimeClasspath
      mainClass = "software.medusa.codefarm.backend.core.codegen.GenerateJooqKt"
      inputs.file(schemaFile).withPathSensitivity(PathSensitivity.NONE)
      outputs.dir(generatedJooq)
      outputs.cacheIf { true }
      argumentProviders.add(
          CommandLineArgumentProvider {
            listOf(schemaFile.asFile.absolutePath, generatedJooq.get().asFile.absolutePath)
          }
      )
    }

sourceSets.main { java.srcDir(generateJooq) }
