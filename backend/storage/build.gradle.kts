plugins {
  alias(libs.plugins.kotlin.jvm)
  `java-test-fixtures`
}

// Where the data lives: the database, its migrations and the stores over it. The only module that
// knows jOOQ: its generated code, under build/generated/jooq, never leaves the stores
dependencies {
  api(project(":backend:core"))
  implementation(libs.jooq)
  implementation(libs.flyway.core)
  implementation(libs.flyway.postgresql)
  implementation(libs.hikari)
  runtimeOnly(libs.postgresql)

  testImplementation(libs.kotlin.test)

  // A real PostgreSQL for the tests that use a database, run from binaries rather than a container
  testFixturesApi(libs.embedded.postgres)
  testFixturesApi(platform(libs.embedded.postgres.binaries.bom))
}

// jOOQ's code is generated from a real PostgreSQL with the migrations applied, by a small program
// of its own source set
val codegen: SourceSet by sourceSets.creating

dependencies {
  "codegenImplementation"(libs.jooq.codegen)
  "codegenImplementation"(libs.flyway.core)
  "codegenImplementation"(libs.flyway.postgresql)
  "codegenImplementation"(libs.embedded.postgres)
  "codegenImplementation"(platform(libs.embedded.postgres.binaries.bom))
  "codegenRuntimeOnly"(libs.postgresql)
}

val migrations = layout.projectDirectory.dir("src/main/resources/db/migration")
val generatedJooq = layout.buildDirectory.dir("generated/jooq")

val generateJooq by
    tasks.registering(JavaExec::class) {
      description = "Generates jOOQ's code from the migrations, applied to an embedded PostgreSQL"
      group = "build"
      classpath = codegen.runtimeClasspath
      mainClass = "software.medusa.codefarm.backend.storage.codegen.GenerateJooqKt"
      inputs.dir(migrations).withPathSensitivity(PathSensitivity.RELATIVE)
      outputs.dir(generatedJooq)
      outputs.cacheIf { true }
      argumentProviders.add(
          CommandLineArgumentProvider {
            listOf(migrations.asFile.absolutePath, generatedJooq.get().asFile.absolutePath)
          }
      )
    }

sourceSets.main { java.srcDir(generateJooq) }
