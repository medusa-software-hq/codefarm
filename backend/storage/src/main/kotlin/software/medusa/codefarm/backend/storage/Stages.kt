package software.medusa.codefarm.backend.storage

import java.sql.Connection
import java.util.UUID

/**
 * What a task is doing. Its agent works on it until it submits work, which an AI reviews if the
 * task asks for it, then its person if it asks for that, and which is then published. A review that
 * asks for changes sends the task back to its agent, with the feedback.
 */
enum class Stage(val id: String, val jobKind: String?) {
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

/** How the feedback of an AI review starts, in the log of the agent it goes to. */
private const val aiFeedbackLead = "The AI review asked for changes:"

/**
 * Moves a task on once its job [jobId] is done: its agent's submitted work to review or publishing,
 * its review's conclusion on, or back to the agent, and its published work to the end.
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
    "publish" -> enter(connection, done.taskId, Stage.Published)
  }
}
