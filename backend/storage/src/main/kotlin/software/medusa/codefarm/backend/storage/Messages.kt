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

/** Reads and writes the messages of jobs' logs, as the API takes them. */
class MessageRows(private val objectMapper: ObjectMapper = ObjectMapper.getDefault()) {
  /** Adds [message] to the log of the job [jobId], which changes its task. */
  fun insert(connection: Connection, jobId: Long, message: ChatMessage) {
    connection.update(
        """
        INSERT INTO messages (job_id, role, content, tool_calls, tool_call_id)
        VALUES (?, ?, ?, ?::jsonb, ?)
        """,
        jobId,
        message.role,
        message.content,
        message.toolCalls?.let { objectMapper.writeValueAsString(it) },
        message.toolCallId,
    )
    connection.update(
        "UPDATE tasks SET updated_at = now() WHERE id = (SELECT task_id FROM jobs WHERE id = ?)",
        jobId,
    )
  }

  /** The log of the job [jobId]. */
  fun ofJob(connection: Connection, jobId: Long): List<ChatMessage> =
      of(connection, "m.job_id = ?", jobId).map { it.second }

  /**
   * What the agent did on the task [taskId] over all its runs, each from the description or the
   * feedback that started it: the log its runs carry on.
   */
  fun ofWork(connection: Connection, taskId: UUID): List<ChatMessage> =
      of(connection, "j.task_id = ? AND j.kind = 'work'", taskId).map { it.second }

  /** The logs of all the jobs of the task [taskId], by their jobs' IDs. */
  fun ofTask(connection: Connection, taskId: UUID): Map<Long, List<ChatMessage>> =
      of(connection, "j.task_id = ?", taskId).groupBy({ it.first }, { it.second })

  private fun of(
      connection: Connection,
      condition: String,
      parameter: Any,
  ): List<Pair<Long, ChatMessage>> =
      connection.query(
          """
          SELECT m.job_id, m.role, m.content, m.tool_calls, m.tool_call_id
          FROM messages m JOIN jobs j ON j.id = m.job_id
          WHERE $condition ORDER BY m.id
          """,
          parameter,
      ) {
        it.getLong("job_id") to
            ChatMessage(
                it.getString("role"),
                it.getString("content"),
                it.getString("tool_calls")?.let { json ->
                  objectMapper.readValue(json, toolCallsType)
                },
                it.getString("tool_call_id"),
            )
      }
}
