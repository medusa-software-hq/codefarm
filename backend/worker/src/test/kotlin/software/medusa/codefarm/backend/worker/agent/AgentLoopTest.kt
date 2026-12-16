package software.medusa.codefarm.backend.worker.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import software.medusa.codefarm.backend.core.RunItem
import software.medusa.codefarm.backend.core.ToolCallId

class AgentLoopTest {
  private fun call(id: String, tool: String = "run") =
      RunItem.ToolCall(ToolCallId(id), tool, JsonObject(emptyMap()))

  private fun output(id: String, output: String) =
      RunItem.ToolOutput(ToolCallId(id), JsonPrimitive(output))

  @Test
  fun `renders a turn's text and calls as one assistant message, and each output after`() {
    val messages =
        renderItems(
            listOf(
                RunItem.Reasoning("thinking"),
                RunItem.Message("Let me look"),
                call("a"),
                call("b"),
                output("a", "one"),
                output("b", "two"),
                RunItem.Message("Done"),
            )
        )
    assertEquals(listOf("assistant", "tool", "tool", "assistant"), messages.map { it.role })
    assertEquals("Let me look", messages[0].content)
    assertEquals(listOf("a", "b"), messages[0].toolCalls?.map { it.id })
    assertEquals("two", messages[2].content)
  }

  @Test
  fun `finds the calls still to answer, and the terminal call that was accepted`() {
    val items = listOf(call("a"), output("a", "ok"), call("s", "submit"), call("c"))
    assertEquals(listOf("s", "c"), unansweredCalls(items).map { it.id.value })
    assertNull(acceptedTerminalCall(items, setOf("submit")))
    val refused = items + RunItem.ToolOutput(ToolCallId("s"), JsonPrimitive("Error: no"))
    assertNull(acceptedTerminalCall(refused, setOf("submit")))
    val done = items + RunItem.ToolOutput(ToolCallId("s"), accepted)
    assertEquals("s", acceptedTerminalCall(done, setOf("submit"))?.id?.value)
  }

  @Test
  fun `keeps arguments that aren't a JSON object, for the tool to refuse`() {
    val items = itemsOf(ModelTurn(null, null, listOf(ModelToolCall("run", "not json"))))
    val call = items.single() as RunItem.ToolCall
    assertEquals(JsonPrimitive("not json"), call.arguments[unreadableArgumentsKey])
  }
}
