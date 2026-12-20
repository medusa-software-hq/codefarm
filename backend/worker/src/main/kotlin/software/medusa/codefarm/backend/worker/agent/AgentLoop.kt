package software.medusa.codefarm.backend.worker.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import software.medusa.codefarm.backend.core.RunId
import software.medusa.codefarm.backend.core.RunItem
import software.medusa.codefarm.backend.core.ToolCallId
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.domain_logic.JobClaim
import software.medusa.codefarm.backend.domain_logic.RunService

/** The tools of one run: what the model may call, and how each call is done. */
interface AgentTools {
  val specs: List<ToolSpec>

  /** The tools whose accepted call ends the run. */
  val terminal: Set<String>

  /**
   * Does [call], given the run's [items] so far, and answers its output. A terminal tool answers
   * [accepted] to end the run; anything else is an ordinary output, and the agent carries on.
   */
  suspend fun execute(call: RunItem.ToolCall, items: List<RunItem>): JsonElement
}

/** The output of a terminal tool that ends the run. */
val accepted: JsonElement = JsonObject(mapOf("accepted" to JsonPrimitive(true)))

/** Turns a run's items into the model's input. */
typealias Render = (List<RunItem>) -> List<ChatMessage>

/** A run took more model calls than a job may make; the job fails, and is retried later. */
class TooManyModelCallsException(limit: Int) :
    RuntimeException("The run made more than $limit model calls in one job")

/**
 * The model loop. It keeps no state of its own: each step follows from the saved items, so resuming
 * after a crash or on another worker is the normal path.
 */
class AgentLoop(
    private val model: Model,
    private val runs: RunService,
    private val maxModelCallsPerJob: Int = defaultMaxModelCalls,
) {
  /** Runs until a terminal call is accepted, and answers that call. */
  suspend fun run(claim: JobClaim, id: RunId, render: Render, tools: AgentTools): RunItem.ToolCall {
    var modelCalls = 0
    while (true) {
      val items = withContext(Dispatchers.IO) { runs.listItems(id) }.map { it.item }
      acceptedTerminalCall(items, tools.terminal)?.let {
        return it
      }
      val call = unansweredCalls(items).firstOrNull()
      val produced =
          if (call != null) {
            listOf(RunItem.ToolOutput(call.id, tools.execute(call, items)))
          } else {
            if (++modelCalls > maxModelCallsPerJob) {
              throw TooManyModelCallsException(maxModelCallsPerJob)
            }
            itemsOf(model.complete(render(items), tools.specs))
          }
      withContext(Dispatchers.IO) { runs.appendItems(claim, id, produced) }
    }
  }

  private companion object {
    const val defaultMaxModelCalls = 400
  }
}

/** The terminal call whose output was [accepted], if any. */
fun acceptedTerminalCall(items: List<RunItem>, terminal: Set<String>): RunItem.ToolCall? {
  val calls = items.filterIsInstance<RunItem.ToolCall>().associateBy { it.id }
  return items
      .filterIsInstance<RunItem.ToolOutput>()
      .filter { isAccepted(it.output) }
      .firstNotNullOfOrNull { output -> calls[output.callId]?.takeIf { it.tool in terminal } }
}

private fun isAccepted(output: JsonElement) =
    (output as? JsonObject)?.get("accepted")?.let { (it as? JsonPrimitive)?.booleanOrNull } == true

/** The calls with no output yet, in order. */
fun unansweredCalls(items: List<RunItem>): List<RunItem.ToolCall> {
  val answered = items.filterIsInstance<RunItem.ToolOutput>().map { it.callId }.toSet()
  return items.filterIsInstance<RunItem.ToolCall>().filter { it.id !in answered }
}

/** The items of a model's turn, its calls given IDs of our own. */
fun itemsOf(turn: ModelTurn): List<RunItem> = buildList {
  turn.reasoning?.let { add(RunItem.Reasoning(it)) }
  turn.text?.let { add(RunItem.Message(it)) }
  turn.toolCalls.forEach {
    add(
        RunItem.ToolCall(
            ToolCallId("call_${newUuid().toString().take(idLength)}"),
            it.name,
            argumentsOf(it),
        )
    )
  }
  // A turn with nothing in it still counts, so the renderer can nudge the model
  if (isEmpty()) add(RunItem.Message(""))
}

private const val idLength = 12

/** The key under which arguments that aren't a JSON object are kept, for the tool to refuse. */
const val unreadableArgumentsKey = "_unreadable"

private fun argumentsOf(call: ModelToolCall): JsonObject =
    try {
      Json.parseToJsonElement(call.arguments).jsonObject
    } catch (_: IllegalArgumentException) {
      JsonObject(mapOf(unreadableArgumentsKey to JsonPrimitive(call.arguments)))
    }

/**
 * Renders the items for the model after [prefix]: consecutive text and calls become one assistant
 * message, and each output a tool message.
 */
fun renderItems(items: List<RunItem>): List<ChatMessage> {
  val messages = mutableListOf<ChatMessage>()
  var text: String? = null
  val calls = mutableListOf<ChatToolCall>()
  fun flush() {
    if (text != null || calls.isNotEmpty()) {
      messages += ChatMessage("assistant", text, calls.toList().ifEmpty { null })
    }
    text = null
    calls.clear()
  }
  for (item in items) {
    when (item) {
      is RunItem.Reasoning -> Unit
      is RunItem.Message -> {
        if (calls.isNotEmpty()) flush()
        text = listOfNotNull(text, item.text.ifEmpty { null }).joinToString("\n\n").ifEmpty { null }
      }
      is RunItem.ToolCall ->
          calls +=
              ChatToolCall(item.id.value, ChatFunctionCall(item.tool, item.arguments.toString()))
      is RunItem.ToolOutput -> {
        flush()
        messages += ChatMessage("tool", textOf(item.output), toolCallId = item.callId.value)
      }
    }
  }
  flush()
  return messages
}

/** An output as the model reads it: a string as is, anything else as JSON. */
fun textOf(output: JsonElement): String =
    (output as? JsonPrimitive)?.takeIf { it.isString }?.content ?: output.toString()
