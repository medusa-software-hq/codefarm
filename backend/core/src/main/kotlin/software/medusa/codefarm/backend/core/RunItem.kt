package software.medusa.codefarm.backend.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Our own ID of a tool call, however it is rendered for the model. */
@Serializable @JvmInline value class ToolCallId(val value: String)

/**
 * One saved step of a run: what the model produced, a tool call or a tool's output. Items store our
 * own tool calls, with tool names our code knows, however they are rendered for the LLM.
 *
 * A new version reads what an older one saved, so a change here adds first and removes in a later
 * deploy.
 */
@Serializable
sealed interface RunItem {
  /** Text the model wrote. */
  @Serializable @SerialName("message") data class Message(val text: String) : RunItem

  /** The model's reasoning, when the provider returns it. */
  @Serializable @SerialName("reasoning") data class Reasoning(val text: String) : RunItem

  /** A tool the model called. */
  @Serializable
  @SerialName("toolCall")
  data class ToolCall(val id: ToolCallId, val tool: String, val arguments: JsonObject) : RunItem

  /** What a called tool returned. */
  @Serializable
  @SerialName("toolOutput")
  data class ToolOutput(val callId: ToolCallId, val output: JsonElement) : RunItem
}
