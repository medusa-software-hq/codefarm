plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.ksp)
  alias(libs.plugins.micronaut.library)
  alias(libs.plugins.fabrikt)
}

// The service: the API's controllers over the storage, and the starter that brings it up
dependencies {
  api(project(":backend:common"))
  api(project(":backend:storage"))

  implementation("io.micronaut:micronaut-context-propagation")
  implementation("io.micronaut:micronaut-http-server-netty")
  implementation("io.micronaut.kotlin:micronaut-kotlin-runtime")

  testImplementation(testFixtures(project(":backend:storage")))
  testImplementation("io.micronaut:micronaut-http-client")
  testImplementation(libs.kotlin.test)
}

micronaut {
  runtime("netty")
  testRuntime("junit5")
  processing {
    incremental(true)
    annotations("software.medusa.codefarm.*")
  }
}

// The API is what its OpenAPI document says: the controllers' interfaces, and the models they take
// and answer with, are generated from it, and the service serves the document itself
fabrikt {
  generate("api") {
    apiFile = file("src/main/resources/openapi/api.yaml")
    basePackage = "software.medusa.codefarm.backend.service.api"
    validationLibrary = NoValidation
    typeOverrides { uri = String }
    controller {
      generate = enabled
      target = Micronaut
      groupByTag = enabled
    }
    model {
      micronautSerdeable = enabled
      serializationLibrary = Jackson2
    }
  }
}

// Fabrikt leaves out the @JsonValue of the enums it makes @Serdeable, without which Micronaut Serde
// writes them by their Kotlin names, like EDITING, rather than as the document names them; this
// marks their value as Micronaut Serde's own @SerValue, after whichever task generates them (the
// processors don't take Jackson's @JsonValue there for it)
val fabriktOutput = layout.buildDirectory.dir("generated/sources/fabrikt")

tasks
    .matching { it.name.startsWith("fabriktGenerate") }
    .configureEach {
      val output = fabriktOutput
      doLast {
        output
            .get()
            .asFileTree
            .matching { include("**/models/*.kt") }
            .forEach { file ->
              val text = file.readText()
              // Once only, as either task may run after the other has, keeping its files
              if ("public enum class" in text && "SerdeConfig.SerValue" !in text) {
                val property = "  public val `value`: String,"
                check(property in text) {
                  "Fabrikt no longer writes ${file.name}'s value as expected"
                }
                val import = "import io.micronaut.serde.`annotation`.Serdeable\n"
                check(import in text) { "Fabrikt no longer imports Serdeable in ${file.name}" }
                file.writeText(
                    text
                        .replace(
                            import,
                            "import io.micronaut.serde.config.annotation.SerdeConfig\n$import",
                        )
                        .replace(property, "  @get:SerdeConfig.SerValue\n$property")
                )
              }
            }
      }
    }

// KSP reads the generated sources too, for the Micronaut processors to see the controllers; its
// tasks are registered once Kotlin's are, so they're matched by name
tasks.matching { it.name == "kspKotlin" }.configureEach { dependsOn("fabriktGenerate") }

// What Fabrikt generates is formatted as it writes it, not as ktfmt would
tasks.withType<com.ncorti.ktfmt.gradle.tasks.KtfmtBaseTask>().configureEach {
  val generated = layout.buildDirectory.dir("generated").get().asFile
  exclude { it.file.startsWith(generated) }
}
