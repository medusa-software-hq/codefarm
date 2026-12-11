package software.medusa.codefarm.backend.storage

import io.micronaut.serde.ObjectMapper
import java.io.IOException
import java.sql.Connection
import java.util.UUID

/** How much of the task's ID names its branch: enough to tell a person's tasks apart. */
internal const val branchIdLength = 8

/**
 * The state of a cycle: `past`; for the current one, `editing`, `running` or `done`; or `draft`,
 * for one to come.
 */
internal object CycleStates {
  const val past = "past"
  const val editing = "editing"
  const val running = "running"
  const val done = "done"
  const val draft = "draft"

  /** The states of the current cycle. */
  val current = setOf(editing, running, done)

  /** The states of a cycle whose graph may change. */
  val editable = setOf(editing, draft)
}

/** Writes what [draft] says of the task [id]. */
internal fun writeDraft(connection: Connection, id: UUID, draft: TaskDraft) {
  connection.update(
      """
      UPDATE tasks SET title = ?, description = ?, ai_review = ?, human_review = ?,
        updated_at = now()
      WHERE id = ?
      """,
      draft.title,
      draft.description,
      draft.reviews.ai,
      draft.reviews.human,
      id,
  )
  connection.update("DELETE FROM task_repositories WHERE task_id = ?", id)
  draft.repositories.forEachIndexed { position, repository ->
    connection.update(
        "INSERT INTO task_repositories (task_id, position, repository) VALUES (?, ?, ?)",
        id,
        position,
        repository,
    )
  }
}

/**
 * Holds the person's cycles until the transaction ends, so two requests at once can't both change
 * which is current.
 */
internal fun lockCycles(connection: Connection, owner: String) {
  connection.query("SELECT pg_advisory_xact_lock(hashtext(?))", owner) { true }
}

/** The person's current cycle and its state, creating one to edit if they have none. */
internal fun currentCycleOf(connection: Connection, owner: String): Pair<UUID, String> {
  lockCycles(connection, owner)
  return connection
      .query(
          "SELECT id, state FROM cycles WHERE owner = ? AND state IN ('editing', 'running', 'done')",
          owner,
      ) {
        it.getObject("id", UUID::class.java) to it.getString("state")
      }
      .singleOrNull() ?: (newCycle(connection, owner, CycleStates.editing) to CycleStates.editing)
}

/** Adds a cycle in [state] after the person's last. */
internal fun newCycle(connection: Connection, owner: String, state: String): UUID {
  val id = UUID.randomUUID()
  connection.update(
      """
      INSERT INTO cycles (id, owner, state, position)
      SELECT ?, ?, ?, coalesce(max(position), 0) + 1 FROM cycles WHERE owner = ?
      """,
      id,
      owner,
      state,
      owner,
  )
  return id
}

/** The state of the person's cycle [id], if they have it, holding it until the transaction ends. */
internal fun cycleStateOf(connection: Connection, owner: String, id: UUID): String? =
    connection
        .query("SELECT state FROM cycles WHERE id = ? AND owner = ? FOR UPDATE", id, owner) {
          it.getString(1)
        }
        .singleOrNull()

/**
 * The cycle the person's task [id] is in, and its state, if they have such a task, holding the
 * cycle until the transaction ends.
 */
internal fun cycleOfTask(connection: Connection, owner: String, id: UUID): Pair<UUID, String>? =
    connection
        .query(
            """
            SELECT c.id, c.state FROM tasks t JOIN cycles c ON c.id = t.cycle_id
            WHERE t.id = ? AND t.owner = ? FOR UPDATE OF c
            """,
            id,
            owner,
        ) {
          it.getObject("id", UUID::class.java) to it.getString("state")
        }
        .singleOrNull()

/** Whether the task [from] depends on the task [to], through any others, or is it. */
internal fun dependsOnTransitively(connection: Connection, from: UUID, to: UUID): Boolean =
    connection
        .query(
            """
            WITH RECURSIVE reached(id) AS (
              SELECT ?::uuid
              UNION SELECT d.depends_on FROM task_dependencies d JOIN reached r ON d.task_id = r.id
            )
            SELECT 1 FROM reached WHERE id = ?
            """,
            from,
            to,
        ) {
          true
        }
        .isNotEmpty()

/** The tasks of the cycle [id], as its graph shows them. */
internal fun tasksOf(connection: Connection, id: UUID): List<TaskNode> {
  val dependencies =
      connection
          .query(
              """
              SELECT d.task_id, d.depends_on FROM task_dependencies d
              JOIN tasks t ON t.id = d.task_id WHERE t.cycle_id = ?
              """,
              id,
          ) {
            it.getObject(1, UUID::class.java) to it.getObject(2, UUID::class.java)
          }
          .groupBy({ it.first }, { it.second })
  val repositories =
      connection
          .query(
              """
              SELECT r.task_id, r.repository FROM task_repositories r
              JOIN tasks t ON t.id = r.task_id WHERE t.cycle_id = ? ORDER BY r.position
              """,
              id,
          ) {
            it.getObject(1, UUID::class.java) to it.getString(2)
          }
          .groupBy({ it.first }, { it.second })
  return connection.query(
      """
      SELECT t.id, t.title, t.stage, j.state, j.step, right(j.partial, $partialTail) AS partial,
        (SELECT m.tool_calls -> -1 -> 'function' FROM messages m
          WHERE m.job_id = j.id ORDER BY m.id DESC LIMIT 1) AS last_call
      FROM tasks t
      LEFT JOIN LATERAL (
        SELECT id, state, step, partial FROM jobs WHERE task_id = t.id ORDER BY id DESC LIMIT 1
      ) j ON true
      WHERE t.cycle_id = ? ORDER BY t.created_at, t.id
      """,
      id,
  ) {
    val taskId = it.getObject("id", UUID::class.java)
    val state = it.getString("state")
    TaskNode(
        taskId,
        it.getString("title"),
        it.getString("stage"),
        state,
        dependencies[taskId].orEmpty(),
        repositories[taskId].orEmpty(),
        activityOf(state, it.getString("step"), it.getString("partial"), it.getString("last_call")),
    )
  }
}

/** How much of the end of what the agent is writing is read, to show its last line. */
private const val partialTail = 400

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
private fun <T> parsed(json: String, type: Class<T>): T? =
    try {
      activityMapper.readValue(json, type)
    } catch (_: IOException) {
      null
    }

/**
 * Stops the tasks of the cycle [id]: cancels their jobs, and takes those that weren't published
 * back to drafts, which carry on where they left off when they run again.
 */
internal fun stopTasks(connection: Connection, id: UUID) {
  connection.update(
      """
      UPDATE jobs SET state = 'cancelled', partial = NULL, step = NULL, updated_at = now()
      WHERE state IN $activeStates AND task_id IN (SELECT id FROM tasks WHERE cycle_id = ?)
      """,
      id,
  )
  connection.update(
      "UPDATE tasks SET stage = 'draft' WHERE cycle_id = ? AND stage <> 'published'",
      id,
  )
}
