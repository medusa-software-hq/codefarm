package software.medusa.codefarm.backend.storage

import com.fasterxml.jackson.annotation.JsonProperty
import io.micronaut.core.type.Argument
import io.micronaut.serde.ObjectMapper
import io.micronaut.serde.annotation.Serdeable
import java.sql.Connection
import java.util.UUID

@Serdeable data class ToolCallFunction(val name: String, val arguments: String)

/** The model's call of a tool, which a `tool` message with the same [id] answers. */
@Serdeable
data class ToolCall(val id: String, val function: ToolCallFunction, val type: String = "function")

/** A message of a task's log, in the shape of OpenAI's chat completions API. */
@Serdeable
data class ChatMessage(
    val role: String,
    val content: String?,
    @param:JsonProperty("tool_calls")
    @get:JsonProperty("tool_calls")
    val toolCalls: List<ToolCall>? = null,
    @param:JsonProperty("tool_call_id")
    @get:JsonProperty("tool_call_id")
    val toolCallId: String? = null,
)

private val toolCallsType = Argument.listOf(ToolCall::class.java)

/** Reads and writes the messages of tasks' logs, as the API takes them. */
class MessageRows(private val objectMapper: ObjectMapper = ObjectMapper.getDefault()) {
  fun insert(connection: Connection, taskId: UUID, message: ChatMessage) {
    connection.update(
        """
        INSERT INTO messages (task_id, role, content, tool_calls, tool_call_id)
        VALUES (?, ?, ?, ?::jsonb, ?)
        """,
        taskId,
        message.role,
        message.content,
        message.toolCalls?.let { objectMapper.writeValueAsString(it) },
        message.toolCallId,
    )
    connection.update("UPDATE tasks SET updated_at = now() WHERE id = ?", taskId)
  }

  fun of(connection: Connection, taskId: UUID): List<ChatMessage> =
      connection.query(
          """
          SELECT role, content, tool_calls, tool_call_id FROM messages
          WHERE task_id = ? ORDER BY id
          """,
          taskId,
      ) {
        ChatMessage(
            it.getString("role"),
            it.getString("content"),
            it.getString("tool_calls")?.let { json -> objectMapper.readValue(json, toolCallsType) },
            it.getString("tool_call_id"),
        )
      }
}
