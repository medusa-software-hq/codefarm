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
    /** How its latest run went, if it was run: as [JobView.state] says. */
    val state: String?,
)

/** How the latest run of a task is going. */
@Serdeable
data class JobView(
    /** `queued`, `running`, `done`, `failed` or `cancelled`. */
    val state: String,
    /** The answer being written, not saved as a message yet. */
    val partial: String?,
    /** What the worker is doing besides asking the model, e.g. starting the sandbox. */
    val step: String?,
    val error: String?,
)

/** A repository a task works on, as `owner/name` on GitHub, and where its work was published. */
@Serdeable data class TaskRepository(val name: String, val pullRequestUrl: String?)

// With its lists even when they're empty
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class TaskView(
    val id: UUID,
    val title: String,
    val description: String,
    /** The branch the task's work is published to, in each of its repositories. */
    val branch: String,
    val repositories: List<TaskRepository>,
    /** The agent's log: the description, any feedback, and what the agent did. */
    val messages: List<ChatMessage>,
    val job: JobView?,
)

/** The states of a run that's not over, which a task has one of at most. */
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
            SELECT t.id, t.title, t.updated_at,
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
              it.getString("state"),
          )
        }
      }

  fun task(owner: String, id: UUID): TaskView? =
      dataSource.connection.use { connection ->
        val task =
            connection
                .query(
                    "SELECT title, description, branch FROM tasks WHERE id = ? AND owner = ?",
                    id,
                    owner,
                ) {
                  Triple(it.getString("title"), it.getString("description"), it.getString("branch"))
                }
                .singleOrNull() ?: return null

        val job =
            connection
                .query(
                    """
                    SELECT state, partial, step, error FROM jobs
                    WHERE task_id = ? ORDER BY id DESC LIMIT 1
                    """,
                    id,
                ) {
                  JobView(
                      it.getString("state"),
                      it.getString("partial"),
                      it.getString("step"),
                      it.getString("error"),
                  )
                }
                .singleOrNull()

        TaskView(
            id,
            task.first,
            task.second,
            task.third,
            repositoriesOf(connection, id),
            messageRows.of(connection, id),
            job,
        )
      }

  /**
   * Creates a task working on [repositories], publishing to a branch of its own, with its
   * description as the first message of its log, and a job to run it.
   */
  fun create(owner: String, title: String, description: String, repositories: List<String>): UUID =
      dataSource.transaction { connection ->
        val id = UUID.randomUUID()
        connection.update(
            "INSERT INTO tasks (id, owner, title, description, branch) VALUES (?, ?, ?, ?, ?)",
            id,
            owner,
            title,
            description,
            "codefarm/task-${id.toString().take(branchIdLength)}",
        )
        repositories.forEachIndexed { position, repository ->
          connection.update(
              "INSERT INTO task_repositories (task_id, position, repository) VALUES (?, ?, ?)",
              id,
              position,
              repository,
          )
        }
        messageRows.insert(connection, id, ChatMessage("user", description))
        queueJob(connection, id)
        id
      }

  /** What came of asking to run a task. */
  enum class QueueResult {
    Queued,
    NotFound,
    Busy,
  }

  /** Adds feedback on a task that isn't running, and a job to run it again with it. */
  fun addFeedback(owner: String, id: UUID, content: String): QueueResult = queue(owner, id, content)

  /** Queues a job to run a task again as it stands, if it isn't running. */
  fun retry(owner: String, id: UUID): QueueResult = queue(owner, id, null)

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

  private fun queue(owner: String, id: UUID, content: String?): QueueResult =
      dataSource.transaction { connection ->
        // Holds the task, so two requests at once can't both find it idle
        val found =
            connection
                .query("SELECT 1 FROM tasks WHERE id = ? AND owner = ? FOR UPDATE", id, owner) {
                  true
                }
                .isNotEmpty()
        if (!found) return@transaction QueueResult.NotFound

        val busy =
            connection
                .query("SELECT 1 FROM jobs WHERE task_id = ? AND state IN $activeStates", id) {
                  true
                }
                .isNotEmpty()
        if (busy) return@transaction QueueResult.Busy

        content?.let { messageRows.insert(connection, id, ChatMessage("user", it)) }
        queueJob(connection, id)
        QueueResult.Queued
      }

  private fun queueJob(connection: Connection, taskId: UUID) {
    connection.update("INSERT INTO jobs (task_id, state) VALUES (?, 'queued')", taskId)
  }
}

/** How much of the task's ID names its branch: enough to tell a person's tasks apart. */
private const val branchIdLength = 8

/** The repositories of a task, in the order its description names them. */
fun repositoriesOf(connection: Connection, taskId: UUID): List<TaskRepository> =
    connection.query(
        """
        SELECT repository, pull_request_url FROM task_repositories
        WHERE task_id = ? ORDER BY position
        """,
        taskId,
    ) {
      TaskRepository(it.getString("repository"), it.getString("pull_request_url"))
    }
