package software.medusa.codefarm.backend.storage

import java.sql.Connection
import java.time.Duration
import java.util.UUID
import javax.sql.DataSource

/** What the worker needs to know of the task a job runs. */
data class TaskToRun(
    val description: String,
    /** The feedback given on its work since, by its person or by AI reviews, in order. */
    val feedback: List<String>,
    val branch: String,
    val repositories: List<TaskRepository>,
    /** The tasks it depends on, whose work its own builds on. */
    val dependencies: List<Dependency>,
)

/**
 * A task another depends on: its [title], and the [repositories] it submitted to, on its [branch].
 */
data class Dependency(val title: String, val branch: String, val repositories: List<String>)

/**
 * What a job the worker holds reads of its task, and saves as it goes: the agent's steps and what
 * comes of them, only while the worker still holds the job, so a worker that lost it can't write to
 * it.
 */
class JobProgress(
    private val dataSource: DataSource,
    private val messageRows: MessageRows = MessageRows(),
) {
  fun task(job: ClaimedJob): TaskToRun =
      dataSource.connection.use { connection ->
        val (description, branch) =
            connection
                .query("SELECT description, branch FROM tasks WHERE id = ?", job.taskId) {
                  it.getString("description") to it.getString("branch")
                }
                .single()
        val feedback =
            messageRows.ofWork(connection, job.taskId).filter { it.role == "user" }.drop(1)
        TaskToRun(
            description,
            feedback.mapNotNull { it.content },
            branch,
            repositoriesOf(connection, job.taskId),
            dependenciesOf(connection, job.taskId),
        )
      }

  private fun dependenciesOf(connection: Connection, taskId: UUID): List<Dependency> =
      connection
          .query(
              """
              SELECT t.id, t.title, t.branch FROM task_dependencies d
              JOIN tasks t ON t.id = d.depends_on
              WHERE d.task_id = ? ORDER BY t.created_at
              """,
              taskId,
          ) {
            Triple(
                it.getObject("id", UUID::class.java),
                it.getString("title"),
                it.getString("branch"),
            )
          }
          .map { (id, title, branch) ->
            val submitted = repositoriesOf(connection, id).filter { it.title != null }
            Dependency(title, branch, submitted.map { it.name })
          }

  /**
   * Records that the agent submitted its work in [repository], to be published with [title] and
   * [description], if the worker still holds the job.
   */
  fun setSubmitted(
      job: ClaimedJob,
      repository: String,
      title: String,
      description: String,
  ): Boolean = dataSource.transaction { connection ->
    val held =
        connection.update(
            "UPDATE jobs SET submitted = true WHERE id = ? AND claim = ? AND state = 'running'",
            job.id,
            job.claim,
        ) > 0
    if (held) {
      connection.update(
          """
              UPDATE task_repositories SET title = ?, description = ?
              WHERE task_id = ? AND repository = ?
              """,
          title,
          description,
          job.taskId,
          repository,
      )
    }
    held
  }

  /**
   * Records what a review concluded: that the work is [approved], or what must change in it, as
   * [feedback], if the worker still holds the job.
   */
  fun setVerdict(job: ClaimedJob, approved: Boolean, feedback: String): Boolean =
      dataSource.connection.use { connection ->
        connection.update(
            """
            UPDATE jobs SET approved = ?, feedback = ?
            WHERE id = ? AND claim = ? AND state = 'running'
            """,
            approved,
            feedback,
            job.id,
            job.claim,
        ) > 0
      }

  /** Records the pull request a task's work in [repository] was published as. */
  fun setPullRequest(job: ClaimedJob, repository: String, url: String) {
    dataSource.connection.use { connection ->
      connection.update(
          "UPDATE task_repositories SET pull_request_url = ? WHERE task_id = ? AND repository = ?",
          url,
          job.taskId,
          repository,
      )
    }
  }

  /**
   * What the job's agent carries on: for work, what the agent did on the task over all its runs;
   * for a review, its own log.
   */
  fun messages(job: ClaimedJob): List<ChatMessage> =
      dataSource.connection.use {
        if (job.kind == "work") messageRows.ofWork(it, job.taskId)
        else messageRows.ofJob(it, job.id)
      }

  /** Saves what the agent said or a tool answered, if the worker still holds the job. */
  fun append(job: ClaimedJob, message: ChatMessage, lease: Duration): Boolean =
      dataSource.transaction { connection ->
        val held =
            connection.update(
                """
                UPDATE jobs SET partial = NULL, lease_until = now() + ? * interval '1 millisecond',
                  updated_at = now()
                WHERE id = ? AND claim = ? AND state = 'running'
                """,
                lease.toMillis(),
                job.id,
                job.claim,
            ) > 0
        if (held) messageRows.insert(connection, job.id, message)
        held
      }

  /** Saves the answer as it's being written, if the worker still holds the job. */
  fun setPartial(job: ClaimedJob, partial: String, lease: Duration): Boolean =
      dataSource.connection.use { connection ->
        connection.update(
            """
            UPDATE jobs SET partial = ?, lease_until = now() + ? * interval '1 millisecond',
              updated_at = now()
            WHERE id = ? AND claim = ? AND state = 'running'
            """,
            partial,
            lease.toMillis(),
            job.id,
            job.claim,
        ) > 0
      }

  /**
   * Saves what the worker is doing besides asking the model, or clears it with null, if the worker
   * still holds the job.
   */
  fun setStep(job: ClaimedJob, step: String?, lease: Duration): Boolean =
      dataSource.connection.use { connection ->
        connection.update(
            """
            UPDATE jobs SET step = ?, lease_until = now() + ? * interval '1 millisecond',
              updated_at = now()
            WHERE id = ? AND claim = ? AND state = 'running'
            """,
            step,
            lease.toMillis(),
            job.id,
            job.claim,
        ) > 0
      }
}
