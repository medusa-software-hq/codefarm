package software.medusa.codefarm.backend.storage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ActivityTest {
  private val call = """{"name":"run","arguments":"{\"command\":\"npm test\"}"}"""

  @Test
  fun `says nothing of a job that's over`() {
    assertNull(activityOf("done", "Starting the sandbox", "Hi", call))
    assertNull(activityOf(null, null, null, null))
  }

  @Test
  fun `says a queued job is queued`() {
    assertEquals("Queued", activityOf("queued", null, null, null))
  }

  @Test
  fun `prefers the worker's step, then what the agent writes, then the tool it called`() {
    assertEquals("Starting the sandbox…", activityOf("running", "Starting the sandbox", "Hi", call))
    assertEquals("Second line", activityOf("running", null, "First line\nSecond line\n", call))
    assertEquals("run npm test", activityOf("running", null, null, call))
    assertEquals("Thinking…", activityOf("running", null, null, null))
  }

  @Test
  fun `keeps to a few words`() {
    assertEquals(80, activityOf("running", null, "x".repeat(200), null)?.length)
  }

  @Test
  fun `names a call whose arguments aren't JSON`() {
    assertEquals(
        "run",
        activityOf("running", null, null, """{"name":"run","arguments":"not json"}"""),
    )
  }
}
