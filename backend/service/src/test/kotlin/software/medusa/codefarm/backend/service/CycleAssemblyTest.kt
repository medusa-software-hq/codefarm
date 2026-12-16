package software.medusa.codefarm.backend.service

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import software.medusa.codefarm.backend.core.TaskId

class CycleAssemblyTest {
  private fun id(n: Long) = TaskId(UUID(0, n))

  @Test
  fun `finds loops through the graph`() {
    val graph = mapOf(id(1) to setOf(id(2)), id(2) to setOf(id(3)), id(3) to emptySet())
    assertFalse(closesLoop(graph, id(1)))
    assertTrue(closesLoop(graph + (id(3) to setOf(id(1))), id(1)))
  }

  @Test
  fun `titles tasks after their spec's first line`() {
    assertEquals("Fix it", titleOf("  ", "## Fix it\nsoon"))
    assertEquals("Given", titleOf("Given", "Spec"))
  }
}
