package software.medusa.codefarm.backend.storage

import kotlin.test.Test
import kotlin.test.assertEquals

class DatabaseTest {
  @Test
  fun `reads a URL as Neon gives it`() {
    assertEquals(
        JdbcTarget(
            "jdbc:postgresql://ep-x.eu-central-1.aws.neon.tech:5432/neondb?sslmode=require",
            "neondb_owner",
            "p@ss",
        ),
        jdbcTargetOf(
            "postgresql://neondb_owner:p%40ss@ep-x.eu-central-1.aws.neon.tech/neondb?sslmode=require"
        ),
    )
  }

  @Test
  fun `takes a JDBC URL as it is`() {
    assertEquals(
        JdbcTarget("jdbc:postgresql://localhost:5432/x", null, null),
        jdbcTargetOf("jdbc:postgresql://localhost:5432/x"),
    )
  }
}
