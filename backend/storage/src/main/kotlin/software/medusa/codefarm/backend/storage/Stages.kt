package software.medusa.codefarm.backend.storage

import java.sql.Connection
import java.util.UUID

/**
 * What a task is doing. It waits for the tasks it depends on to be published, then its agent works
 * on it until it submits work, which an AI reviews if the task asks for it, then its person if it
 * asks for that, and which is then published. A review that asks for changes sends the task back to
 * its agent, with the feedback.
 */
enum class Stage(val id: String, val jobKind: String?) {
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

/** Has the agent start on the task [taskId], from its description. */
internal fun start(connection: Connection, taskId: UUID, messageRows: MessageRows) {
  val description =
      connection
          .query("SELECT description FROM tasks WHERE id = ?", taskId) { it.getString(1) }
          .single()
  val job = checkNotNull(enter(connection, taskId, Stage.Work))
  messageRows.insert(connection, job, ChatMessage("user", description))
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
    }
  }
}
