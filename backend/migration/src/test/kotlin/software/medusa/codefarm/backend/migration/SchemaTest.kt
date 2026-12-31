package software.medusa.codefarm.backend.migration

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import javax.sql.DataSource
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** Each line describes one thing in the `public` schema, but Flyway's own table. */
private val schemaQuery =
    """
    WITH tables AS (
        SELECT oid, relname FROM pg_class
        WHERE relnamespace = 'public'::regnamespace AND relkind IN ('r', 'p')
          AND relname <> 'flyway_schema_history'
    )
    SELECT format('table %s', relname) FROM tables
    UNION ALL
    SELECT format(
        'column %s.%s %s, not null: %s, default: %s, identity: %s, generated: %s',
        relname, attname, format_type(atttypid, atttypmod), attnotnull,
        pg_get_expr(adbin, adrelid), attidentity, attgenerated
    )
    FROM tables
    JOIN pg_attribute ON attrelid = tables.oid AND attnum > 0 AND NOT attisdropped
    LEFT JOIN pg_attrdef ON adrelid = tables.oid AND adnum = attnum
    UNION ALL
    SELECT format('constraint %s.%s %s', relname, conname, pg_get_constraintdef(pg_constraint.oid))
    FROM tables JOIN pg_constraint ON conrelid = tables.oid
    UNION ALL
    SELECT format('index %s', pg_get_indexdef(indexrelid))
    FROM tables JOIN pg_index ON indrelid = tables.oid
    """
        .trimIndent()

class SchemaTest {
  private val postgres = EmbeddedPostgres.start()

  @AfterTest fun stopPostgres() = postgres.close()

  private fun createDatabase(name: String): DataSource {
    postgres.postgresDatabase.execute("CREATE DATABASE $name")
    return postgres.getDatabase("postgres", name)
  }

  private fun DataSource.execute(sql: String) = connection.use { connection ->
    connection.createStatement().use { it.execute(sql) }
  }

  private fun DataSource.describeSchema(): String = connection.use { connection ->
    connection.createStatement().use { statement ->
      val resultSet = statement.executeQuery(schemaQuery)
      generateSequence { if (resultSet.next()) resultSet.getString(1) else null }
          .sorted()
          .joinToString("\n")
    }
  }

  private fun readSchemaFile(): String =
      checkNotNull(javaClass.getResource("/schema.sql")) { "core has no schema.sql" }.readText()

  @Test
  fun `the migrations make the schema that schema_sql describes`() {
    val migratedDatabase = createDatabase("migrated").also(::migrateDatabase)
    val describedDatabase = createDatabase("described").also { it.execute(readSchemaFile()) }

    assertEquals(describedDatabase.describeSchema(), migratedDatabase.describeSchema())
  }

  @Test
  fun `tells schemas apart by their constraints and indexes`() {
    val database = createDatabase("described").also { it.execute(readSchemaFile()) }
    val originalSchema = database.describeSchema()

    database.execute("CREATE INDEX added ON inquiries (asked_at)")
    val indexedSchema = database.describeSchema()
    assertNotEquals(originalSchema, indexedSchema)

    database.execute("ALTER TABLE inquiries DROP CONSTRAINT inquiries_one_result")
    assertNotEquals(indexedSchema, database.describeSchema())
  }
}
