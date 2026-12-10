package software.medusa.codefarm.backend.storage

import com.fasterxml.jackson.annotation.JsonInclude
import io.micronaut.serde.annotation.Serdeable
import java.sql.Connection
import java.util.UUID
import javax.sql.DataSource

@Serdeable
data class TaskSummary(
    val id: UUID,
    val title: String,
    /** When it last changed, in milliseconds since the epoch. */
    val updatedAt: Long,
    /** What it's doing, as [TaskView.stage] says. */
    val stage: String,
    /** How its latest job went: as [JobView.state] says. */
    val state: String?,
)

/** A job of a task, with its log. */
// With its lists even when they're empty
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class JobView(
    /** `work`, where the agent works, `review`, where an AI reviews, or `publish`. */
    val kind: String,
    /** `queued`, `running`, `done`, `failed` or `cancelled`. */
    val state: String,
    /** The answer being written, not saved as a message yet. */
    val partial: String?,
    /** What the worker is doing besides asking the model, e.g. starting the sandbox. */
    val step: String?,
    val error: String?,
    /** What a review concluded: whether it approved the work, or asked for changes. */
    val approved: Boolean?,
    /**
     * Its log: for work, the description or feedback that started it and what the agent did; for a
     * review, what the reviewer was asked and did.
     */
    val messages: List<ChatMessage>,
)

/**
 * A repository a task works on, as `owner/name` on GitHub, what the agent submitted there, to be
 * published with [title] and [description], and the pull request it was published as.
 */
@Serdeable
data class TaskRepository(
    val name: String,
    val title: String?,
    val description: String?,
    val pullRequestUrl: String?,
)

// With its lists even when they're empty
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class TaskView(
    val id: UUID,
    val title: String,
    val description: String,
    /** The branch the task's work is submitted to, in each of its repositories. */
    val branch: String,
    /** Whether an AI reviews its work before it's published. */
    val aiReview: Boolean,
    /** Whether its person reviews its work before it's published, after any AI review. */
    val humanReview: Boolean,
    /** `work`, `ai_review`, `human_review`, `publish` or `published`, as [Stage] says. */
    val stage: String,
    val repositories: List<TaskRepository>,
    /** Its jobs, in order: its agent's runs, its reviews, and publishing it. */
    val jobs: List<JobView>,
)

/** The states of a job that's not over, which a task has one of at most. */
const val activeStates = "('queued', 'running')"

/** Keeps the people's tasks, each seen only by whoever created it. */
class TaskStore(
    private val dataSource: DataSource,
    private val messageRows: MessageRows = MessageRows(),
) {
  fun tasks(owner: String): List<TaskSummary> =
      dataSource.connection.use { connection ->
        connection.query(
            """
            SELECT t.id, t.title, t.updated_at, t.stage,
              (SELECT j.state FROM jobs j WHERE j.task_id = t.id ORDER BY j.id DESC LIMIT 1)
                AS state
            FROM tasks t WHERE t.owner = ? ORDER BY t.updated_at DESC
            """,
            owner,
        ) {
          TaskSummary(
              it.getObject("id", UUID::class.java),
              it.getString("title"),
              it.getTimestamp("updated_at").time,
              it.getString("stage"),
              it.getString("state"),
          )
        }
      }

  fun task(owner: String, id: UUID): TaskView? =
      dataSource.connection.use { connection ->
        val task =
            connection
                .query(
                    """
                    SELECT title, description, branch, ai_review, human_review, stage FROM tasks
                    WHERE id = ? AND owner = ?
                    """,
                    id,
                    owner,
                ) {
                  TaskView(
                      id,
                      it.getString("title"),
                      it.getString("description"),
                      it.getString("branch"),
                      it.getBoolean("ai_review"),
                      it.getBoolean("human_review"),
                      it.getString("stage"),
                      emptyList(),
                      emptyList(),
                  )
                }
                .singleOrNull() ?: return null

        val logs = messageRows.ofTask(connection, id)
        val jobs =
            connection.query(
                """
                SELECT id, kind, state, partial, step, error, approved FROM jobs
                WHERE task_id = ? ORDER BY id
                """,
                id,
            ) {
              JobView(
                  it.getString("kind"),
                  it.getString("state"),
                  it.getString("partial"),
                  it.getString("step"),
                  it.getString("error"),
                  it.getObject("approved") as Boolean?,
                  logs[it.getLong("id")].orEmpty(),
              )
            }

        task.copy(repositories = repositoriesOf(connection, id), jobs = jobs)
      }

  /**
   * Creates a task working on [repositories], submitting to a branch of its own, reviewed as
   * [reviews] says before it's published, with a job to run it, whose log starts with its
   * description.
   */
  fun create(
      owner: String,
      title: String,
      description: String,
      repositories: List<String>,
      reviews: Reviews,
  ): UUID = dataSource.transaction { connection ->
    val id = UUID.randomUUID()
    connection.update(
        """
            INSERT INTO tasks (id, owner, title, description, branch, ai_review, human_review, stage)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """,
        id,
        owner,
        title,
        description,
        "codefarm/task-${id.toString().take(branchIdLength)}",
        reviews.ai,
        reviews.human,
        Stage.Work.id,
    )
    repositories.forEachIndexed { position, repository ->
      connection.update(
          "INSERT INTO task_repositories (task_id, position, repository) VALUES (?, ?, ?)",
          id,
          position,
          repository,
      )
    }
    val job = checkNotNull(enter(connection, id, Stage.Work))
    messageRows.insert(connection, job, ChatMessage("user", description))
    id
  }

  /** What came of asking to move a task on. */
  enum class QueueResult {
    Queued,
    NotFound,
    /** A job of the task is running. */
    Busy,
    /** The task isn't at a stage the ask fits, e.g. approving work nobody asked to review. */
    WrongStage,
  }

  /**
   * Adds feedback on a task that isn't running, at any stage, and a job for its agent to work on it
   * again with it.
   */
  fun addFeedback(owner: String, id: UUID, content: String): QueueResult =
      moveOn(owner, id) { connection, _ ->
        val job = checkNotNull(enter(connection, id, Stage.Work))
        messageRows.insert(connection, job, ChatMessage("user", content))
        QueueResult.Queued
      }

  /** Queues a job to do the task's stage again, e.g. after its job failed, if it isn't running. */
  fun retry(owner: String, id: UUID): QueueResult =
      moveOn(owner, id) { connection, stage ->
        if (stage.jobKind == null) return@moveOn QueueResult.WrongStage
        enter(connection, id, stage)
        QueueResult.Queued
      }

  /** Approves the work submitted on a task waiting for its person's review, to publish it. */
  fun approve(owner: String, id: UUID): QueueResult =
      moveOn(owner, id) { connection, stage ->
        if (stage != Stage.HumanReview) return@moveOn QueueResult.WrongStage
        advance(connection, id, stage)
        QueueResult.Queued
      }

  /** Stops running a task; the worker notices at its next step. */
  fun cancel(owner: String, id: UUID): Boolean =
      dataSource.connection.use { connection ->
        connection.update(
            """
            UPDATE jobs SET state = 'cancelled', partial = NULL, step = NULL, updated_at = now()
            WHERE state IN $activeStates AND task_id =
              (SELECT id FROM tasks WHERE id = ? AND owner = ?)
            """,
            id,
            owner,
        ) > 0
      }

  fun delete(owner: String, id: UUID): Boolean =
      dataSource.connection.use { connection ->
        connection.update("DELETE FROM tasks WHERE id = ? AND owner = ?", id, owner) > 0
      }

  /** Moves a task that isn't running on with [block], given its stage. */
  private fun moveOn(
      owner: String,
      id: UUID,
      block: (Connection, Stage) -> QueueResult,
  ): QueueResult = dataSource.transaction { connection ->
    // Holds the task, so two requests at once can't both find it idle
    val stage =
        connection
            .query("SELECT stage FROM tasks WHERE id = ? AND owner = ? FOR UPDATE", id, owner) {
              Stage.of(it.getString(1))
            }
            .singleOrNull() ?: return@transaction QueueResult.NotFound

    val busy =
        connection
            .query("SELECT 1 FROM jobs WHERE task_id = ? AND state IN $activeStates", id) { true }
            .isNotEmpty()
    if (busy) return@transaction QueueResult.Busy

    block(connection, stage)
  }
}

/** How much of the task's ID names its branch: enough to tell a person's tasks apart. */
private const val branchIdLength = 8

/** The repositories of a task, in the order its description names them. */
fun repositoriesOf(connection: Connection, taskId: UUID): List<TaskRepository> =
    connection.query(
        """
        SELECT repository, title, description, pull_request_url FROM task_repositories
        WHERE task_id = ? ORDER BY position
        """,
        taskId,
    ) {
      TaskRepository(
          it.getString("repository"),
          it.getString("title"),
          it.getString("description"),
          it.getString("pull_request_url"),
      )
    }
