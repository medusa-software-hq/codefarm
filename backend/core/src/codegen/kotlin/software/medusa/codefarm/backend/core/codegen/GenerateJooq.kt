package software.medusa.codefarm.backend.core.codegen

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.io.File
import org.jooq.codegen.GenerationTool
import org.jooq.meta.jaxb.Configuration
import org.jooq.meta.jaxb.Database
import org.jooq.meta.jaxb.Generate
import org.jooq.meta.jaxb.Generator
import org.jooq.meta.jaxb.Jdbc
import org.jooq.meta.jaxb.Target

/**
 * Runs the first argument's SQL file on an embedded PostgreSQL, then writes jOOQ's Java code for
 * its `public` schema to the second argument's directory.
 */
fun main(args: Array<String>) {
  val (schemaFile, output) = args
  File(output).deleteRecursively()

  EmbeddedPostgres.start().use { postgres ->
    postgres.postgresDatabase.connection.use { connection ->
      connection.createStatement().use { it.execute(File(schemaFile).readText()) }
    }

    val url = postgres.getJdbcUrl("postgres", "postgres")
    GenerationTool.generate(
        Configuration()
            .withJdbc(Jdbc().withUrl(url).withUser("postgres").withPassword("postgres"))
            .withGenerator(
                Generator()
                    .withName("org.jooq.codegen.JavaGenerator")
                    .withDatabase(
                        Database()
                            .withName("org.jooq.meta.postgres.PostgresDatabase")
                            .withInputSchema("public")
                    )
                    .withGenerate(
                        Generate()
                            .withDaos(false)
                            .withPojos(false)
                            .withRecords(true)
                            .withJavaTimeTypes(true)
                            .withGeneratedAnnotation(false)
                    )
                    .withTarget(
                        Target()
                            .withPackageName("software.medusa.codefarm.backend.core.storage.jooq")
                            .withDirectory(output)
                    )
            )
    )
  }
}
