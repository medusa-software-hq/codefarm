package software.medusa.codefarm.backend.core

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class SerializationTest {
  private val id = UUID.fromString("0b7e5f53-3c39-4d5f-9b0e-4d7a0f1e2a6b")

  @Test
  fun `names job types explicitly`() {
    val job: WorkJob = WorkJob.AttemptJob(TaskAttemptId(id))
    val json = Json.encodeToString(job)
    assertEquals("""{"type":"attempt","attemptId":"$id"}""", json)
    assertEquals(job, Json.decodeFromString<WorkJob>(json))
  }

  @Test
  fun `round-trips run items`() {
    val item: RunItem =
        RunItem.ToolCall(
            ToolCallId("call_1"),
            "readFile",
            buildJsonObject { put("path", JsonPrimitive("README.md")) },
        )
    val json = Json.encodeToString(item)
    assertEquals(
        """{"type":"toolCall","id":"call_1","tool":"readFile","arguments":{"path":"README.md"}}""",
        json,
    )
    assertEquals(item, Json.decodeFromString<RunItem>(json))
  }

  @Test
  fun `parses repository names`() {
    assertEquals(
        RepositoryName("medusa-software-hq/codefarm"),
        RepositoryName.parse(" medusa-software-hq/codefarm "),
    )
    assertEquals(null, RepositoryName.parse("codefarm"))
  }
}
