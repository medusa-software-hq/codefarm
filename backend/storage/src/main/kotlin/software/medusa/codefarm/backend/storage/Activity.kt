package software.medusa.codefarm.backend.storage

import io.micronaut.serde.ObjectMapper
import java.io.IOException

/** How much of the end of what the agent is writing is read, to show its last line. */
internal const val partialTail = 400

/** How long an activity is at most, in characters. */
private const val activityLength = 80

private val activityMapper = ObjectMapper.getDefault()

/**
 * What a job in [state] is doing now, in a few words, if it's queued or running: its [step], the
 * last line of what the agent is writing ([partial]), or the tool it called last ([lastCall], the
 * call's `function` as the API gives it).
 */
internal fun activityOf(
    state: String?,
    step: String?,
    partial: String?,
    lastCall: String?,
): String? =
    when {
      state == "queued" -> "Queued"
      state != "running" -> null
      !step.isNullOrBlank() -> "$step…"
      !partial.isNullOrBlank() ->
          partial.trimEnd().substringAfterLast('\n').takeLast(activityLength)
      lastCall != null -> callSummary(lastCall)
      else -> "Thinking…"
    }

/** A tool's call, as `name command` or `name path`, from its `function` as the API gives it. */
private fun callSummary(function: String): String {
  val call = parsed(function, ToolCallFunction::class.java) ?: return "Thinking…"
  val arguments = parsed(call.arguments, Map::class.java)
  val subject = (arguments?.get("command") ?: arguments?.get("path"))?.toString()
  return listOfNotNull(call.name, subject).joinToString(" ").take(activityLength)
}

/** [json] read as a [type], or null if it isn't one. */
private fun <T : Any> parsed(json: String, type: Class<T>): T? =
    try {
      activityMapper.readValue(json, type)
    } catch (_: IOException) {
      null
    }
