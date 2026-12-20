package software.medusa.codefarm.backend.local_stack

import kotlin.test.Test
import kotlin.test.assertEquals

class DatabaseConnectionTest {
  @Test
  fun `reads Neon's connection strings`() {
    assertEquals(
        DatabaseConnection(
            "jdbc:postgresql://ep-x.eu-central-1.aws.neon.tech/neondb?sslmode=require",
            "owner",
            "p@ss",
        ),
        databaseConnectionOf(
            "postgresql://owner:p%40ss@ep-x.eu-central-1.aws.neon.tech/neondb?sslmode=require"
        ),
    )
  }

  @Test
  fun `takes JDBC URLs as they are`() {
    assertEquals(
        DatabaseConnection("jdbc:postgresql://localhost:5432/codefarm", null, null),
        databaseConnectionOf("jdbc:postgresql://localhost:5432/codefarm"),
    )
  }
}
