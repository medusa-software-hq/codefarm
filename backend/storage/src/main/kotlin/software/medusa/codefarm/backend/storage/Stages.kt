package software.medusa.codefarm.backend.storage

import java.sql.Connection
import java.util.UUID

/**
 * What a task is doing. It's a draft while its cycle is a draft, or the current one being edited,
 * and stays one, unfinished, if its cycle became past before it was published. Once the cycle runs,
 * it waits for the tasks it depends on to be published, then its agent works on it until it submits
 * work, which an AI reviews if the task asks for it, then its person if it asks for that, and which
 * is then published. A review that asks for changes sends the task back to its agent, with the
 * feedback.
 */
enum class Stage(val id: String, val jobKind: String?) {
  /** Its cycle is being edited, and so may it be; or it was left unfinished in a past cycle. */
  Draft("draft", null),
  /** It waits for the tasks it depends on to be published. */
  Waiting("waiting", null),
  /** Its agent works on it. */
  Work("work", "work"),
  /** An AI reviews the work submitted. */
  AiReview("ai_review", "review"),
  /** Its person reviews the work submitted. */
  HumanReview("human_review", null),
  /** The work is being published, as pull requests. */
  Publish("publish", "publish"),
  /** The work was published. */
  Published("published", null);

  companion object {
    fun of(id: String): Stage = entries.single { it.id == id }
  }
}

/** The reviews a task asks for, before its work is published. */
data class Reviews(val ai: Boolean, val human: Boolean)

/** What comes after the work was submitted, or approved by a review at [stage]. */
private fun nextAfter(stage: Stage, reviews: Reviews): Stage =
    when {
      stage == Stage.Work && reviews.ai -> Stage.AiReview
      stage in setOf(Stage.Work, Stage.AiReview) && reviews.human -> Stage.HumanReview
      else -> Stage.Publish
    }

/** Moves the task [taskId] to [stage], queuing the job that does it, if one does; gives its ID. */
internal fun enter(connection: Connection, taskId: UUID, stage: Stage): Long? {
  connection.update(
      "UPDATE tasks SET stage = ?, updated_at = now() WHERE id = ?",
      stage.id,
      taskId,
  )
  return stage.jobKind?.let { kind ->
    connection
        .query(
            "INSERT INTO jobs (task_id, kind, state) VALUES (?, ?, 'queued') RETURNING id",
            taskId,
            kind,
        ) {
          it.getLong(1)
        }
        .single()
  }
}

/** Moves the task [taskId] on from [stage], whose work was submitted or approved. */
internal fun advance(connection: Connection, taskId: UUID, stage: Stage) {
  val reviews =
      connection
          .query("SELECT ai_review, human_review FROM tasks WHERE id = ?", taskId) {
            Reviews(it.getBoolean("ai_review"), it.getBoolean("human_review"))
          }
          .single()
  enter(connection, taskId, nextAfter(stage, reviews))
}

/** How a changed description starts, in the log of the agent that worked on the task before. */
internal const val taskChangedLead = "The task changed, it now reads:"

/**
 * Has the agent start on the task [taskId], from its description, or carry on where it left off, if
 * it worked on it before its cycle was stopped, told of the description if it changed since.
 */
internal fun start(connection: Connection, taskId: UUID, messageRows: MessageRows) {
  val log = messageRows.ofWork(connection, taskId)
  val description =
      connection
          .query("SELECT description FROM tasks WHERE id = ?", taskId) { it.getString(1) }
          .single()
  val told =
      log.lastOrNull { it.role == "user" && it.content?.startsWith(taskChangedLead) == true }
          ?.content
          ?.removePrefix(taskChangedLead)
          ?.trim() ?: log.firstOrNull()?.content
  val job = checkNotNull(enter(connection, taskId, Stage.Work))
  when (told) {
    null -> messageRows.insert(connection, job, ChatMessage("user", description))
    description -> Unit
    else ->
        messageRows.insert(connection, job, ChatMessage("user", "$taskChangedLead\n\n$description"))
  }
}

/** Ends the cycle of the task [taskId] once all its tasks are published. */
private fun endCycleIfDone(connection: Connection, taskId: UUID) {
  connection.update(
      """
      UPDATE cycles c SET state = 'done'
      WHERE c.id = (SELECT cycle_id FROM tasks WHERE id = ?) AND c.state = 'running'
        AND NOT EXISTS (SELECT 1 FROM tasks t WHERE t.cycle_id = c.id AND t.stage <> 'published')
      """,
      taskId,
  )
}

/** Whether every task the task [taskId] depends on was published. */
internal fun isUnblocked(connection: Connection, taskId: UUID): Boolean =
    connection
        .query(
            """
            SELECT 1 FROM task_dependencies d JOIN tasks t ON t.id = d.depends_on
            WHERE d.task_id = ? AND t.stage <> 'published'
            """,
            taskId,
        ) {
          true
        }
        .isEmpty()

/** Starts each waiting task in [taskIds] whose dependencies were all published. */
internal fun startUnblocked(connection: Connection, taskIds: List<UUID>, messageRows: MessageRows) {
  for (taskId in taskIds) {
    val waiting =
        connection
            .query("SELECT 1 FROM tasks WHERE id = ? AND stage = 'waiting' FOR UPDATE", taskId) {
              true
            }
            .isNotEmpty()
    if (waiting && isUnblocked(connection, taskId)) start(connection, taskId, messageRows)
  }
}

/** The tasks that depend on the task [taskId]. */
internal fun dependentsOf(connection: Connection, taskId: UUID): List<UUID> =
    connection.query("SELECT task_id FROM task_dependencies WHERE depends_on = ?", taskId) {
      it.getObject(1, UUID::class.java)
    }

/** How the feedback of an AI review starts, in the log of the agent it goes to. */
private const val aiFeedbackLead = "The AI review asked for changes:"

/**
 * Moves a task on once its job [jobId] is done: its agent's submitted work to review or publishing,
 * its review's conclusion on, or back to the agent, and its published work to the end, starting the
 * tasks that waited for it.
 */
internal fun onDone(connection: Connection, jobId: Long, messageRows: MessageRows) {
  data class Done(
      val taskId: UUID,
      val kind: String,
      val submitted: Boolean,
      val approved: Boolean?,
      val feedback: String?,
  )

  val done =
      connection
          .query(
              "SELECT task_id, kind, submitted, approved, feedback FROM jobs WHERE id = ?",
              jobId,
          ) {
            Done(
                it.getObject("task_id", UUID::class.java),
                it.getString("kind"),
                it.getBoolean("submitted"),
                it.getObject("approved") as Boolean?,
                it.getString("feedback"),
            )
          }
          .single()

  when (done.kind) {
    // An agent that submitted nothing answered, e.g. with a question, and waits for feedback
    "work" -> if (done.submitted) advance(connection, done.taskId, Stage.Work)
    "review" ->
        if (done.approved == true) {
          advance(connection, done.taskId, Stage.AiReview)
        } else {
          val work = checkNotNull(enter(connection, done.taskId, Stage.Work))
          messageRows.insert(
              connection,
              work,
              ChatMessage("user", "$aiFeedbackLead\n\n${done.feedback.orEmpty()}"),
          )
        }
    "publish" -> {
      enter(connection, done.taskId, Stage.Published)
      startUnblocked(connection, dependentsOf(connection, done.taskId), messageRows)
      endCycleIfDone(connection, done.taskId)
    }
  }
}
