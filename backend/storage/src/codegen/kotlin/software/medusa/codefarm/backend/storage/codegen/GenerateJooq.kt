package software.medusa.codefarm.backend.storage.codegen

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.io.File
import org.flywaydb.core.Flyway
import org.jooq.codegen.GenerationTool
import org.jooq.meta.jaxb.Configuration
import org.jooq.meta.jaxb.Database
import org.jooq.meta.jaxb.Generate
import org.jooq.meta.jaxb.Generator
import org.jooq.meta.jaxb.Jdbc
import org.jooq.meta.jaxb.Target

/**
 * Applies the migrations in the first argument's directory to an embedded PostgreSQL, then writes
 * jOOQ's Java code for its `public` schema to the second argument's directory.
 */
fun main(args: Array<String>) {
  val (migrations, output) = args
  File(output).deleteRecursively()

  EmbeddedPostgres.start().use { postgres ->
    val url = postgres.getJdbcUrl("postgres", "postgres")
    Flyway.configure()
        .dataSource(postgres.postgresDatabase)
        .locations("filesystem:$migrations")
        .load()
        .migrate()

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
                            .withExcludes("flyway_schema_history")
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
                            .withPackageName("software.medusa.codefarm.backend.storage.jooq")
                            .withDirectory(output)
                    )
            )
    )
  }
}
