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

/** Another task, related to the one seen. */
@Serdeable data class TaskLink(val id: UUID, val title: String, val stage: String)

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
    /**
     * `waiting`, `work`, `ai_review`, `human_review`, `publish` or `published`, as [Stage] says.
     */
    val stage: String,
    val repositories: List<TaskRepository>,
    /** The tasks it depends on, whose work it builds on once it's published. */
    val dependsOn: List<TaskLink>,
    /** The tasks that depend on it. */
    val dependents: List<TaskLink>,
    /** Its jobs, in order: its agent's runs, its reviews, and publishing it. */
    val jobs: List<JobView>,
)

/** The states of a job that's not over, which a task has one of at most. */
const val activeStates = "('queued', 'running')"

/**
 * A task to create: its [title] and [description], the [repositories] it works on, the [reviews]
 * its work goes through before it's published, and the tasks it [dependsOn].
 */
data class TaskDraft(
    val title: String,
    val description: String,
    val repositories: List<String>,
    val reviews: Reviews,
    val dependsOn: List<UUID>,
)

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

        task.copy(
            repositories = repositoriesOf(connection, id),
            dependsOn = linksOf(connection, "d.task_id = ?", "d.depends_on", id),
            dependents = linksOf(connection, "d.depends_on = ?", "d.task_id", id),
            jobs = jobs,
        )
      }

  /**
   * Creates a task as [draft] says, submitting to a branch of its own. Once the tasks it depends on
   * are published, which they may be already, a job of its agent's work starts it, whose log starts
   * with its description. Answers null, creating nothing, if the owner has no task it depends on.
   */
  fun create(owner: String, draft: TaskDraft): UUID? =
      try {
        dataSource.transaction { connection -> insert(connection, owner, draft) }
      } catch (_: MissingDependencyException) {
        null
      }

  private fun insert(connection: Connection, owner: String, draft: TaskDraft): UUID {
    val id = UUID.randomUUID()
    connection.update(
        """
        INSERT INTO tasks (id, owner, title, description, branch, ai_review, human_review, stage)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
        """,
        id,
        owner,
        draft.title,
        draft.description,
        "codefarm/task-${id.toString().take(branchIdLength)}",
        draft.reviews.ai,
        draft.reviews.human,
        Stage.Waiting.id,
    )
    draft.repositories.forEachIndexed { position, repository ->
      connection.update(
          "INSERT INTO task_repositories (task_id, position, repository) VALUES (?, ?, ?)",
          id,
          position,
          repository,
      )
    }
    for (dependency in draft.dependsOn.distinct()) {
      val added =
          connection.update(
              """
              INSERT INTO task_dependencies (task_id, depends_on)
              SELECT ?, id FROM tasks WHERE id = ? AND owner = ?
              """,
              id,
              dependency,
              owner,
          )
      // Rolls back what was written
      if (added == 0) throw MissingDependencyException()
    }
    if (isUnblocked(connection, id)) start(connection, id, messageRows)
    return id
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
      moveOn(owner, id) { connection, stage ->
        // Its agent starts once the tasks it depends on are published
        if (stage == Stage.Waiting) return@moveOn QueueResult.WrongStage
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

  /** Deletes a task, starting the tasks that waited only for it. */
  fun delete(owner: String, id: UUID): Boolean = dataSource.transaction { connection ->
    val dependents = dependentsOf(connection, id)
    val deleted = connection.update("DELETE FROM tasks WHERE id = ? AND owner = ?", id, owner) > 0
    if (deleted) startUnblocked(connection, dependents, messageRows)
    deleted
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

/** A task depends on one its owner has no such task as. */
private class MissingDependencyException : RuntimeException()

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

/**
 * The tasks the dependencies matching [condition] lead to, through [other], in the order created.
 */
private fun linksOf(
    connection: Connection,
    condition: String,
    other: String,
    taskId: UUID,
): List<TaskLink> =
    connection.query(
        """
        SELECT t.id, t.title, t.stage FROM task_dependencies d JOIN tasks t ON t.id = $other
        WHERE $condition ORDER BY t.created_at
        """,
        taskId,
    ) {
      TaskLink(it.getObject("id", UUID::class.java), it.getString("title"), it.getString("stage"))
    }
