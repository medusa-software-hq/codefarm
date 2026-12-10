package software.medusa.codefarm.backend.storage

import com.fasterxml.jackson.annotation.JsonInclude
import io.micronaut.serde.annotation.Serdeable
import java.sql.Connection
import java.util.UUID
import javax.sql.DataSource

/** A task as its cycle's graph shows it. */
// With its lists even when they're empty
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class TaskNode(
    val id: UUID,
    val title: String,
    /** What it's doing, as [TaskView.stage] says. */
    val stage: String,
    /** How its latest job went, if it has one: as [JobView.state] says. */
    val state: String?,
    /** The tasks it depends on: the graph's edges into it. */
    val dependsOn: List<UUID>,
)

/** A cycle and its graph of tasks. */
// With its lists even when they're empty
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class CycleView(
    val id: UUID,
    /** `editing`, `running` or `done`. */
    val state: String,
    /** Its tasks, in the order they were added. */
    val tasks: List<TaskNode>,
)

/**
 * What a task is to do: its [title], its [description], the [repositories] it works on, as
 * `owner/name`, each one listed by [RepositoryStore], and the [reviews] its work goes through
 * before it's published.
 */
data class TaskDraft(
    val title: String,
    val description: String,
    val repositories: List<String>,
    val reviews: Reviews,
)

/** What came of editing a cycle or running it. */
sealed interface CycleResult {
  /** Done, to the task [id] if it's about one. */
  data class Done(val id: UUID? = null) : CycleResult

  data object NotFound : CycleResult

  /** The cycle isn't in the state this needs, e.g. it runs, and its graph is frozen. */
  data class WrongState(val reason: String) : CycleResult

  /** It would break the graph, as [reason] says. */
  data class Invalid(val reason: String) : CycleResult
}

private const val frozen = "The cycle runs, so its graph can't change until it's done or stopped"

/**
 * The people's cycles. Each person has one at a time: while it's edited, its tasks are drafts that
 * they add, change, connect and delete; running it starts the tasks whose dependencies are
 * published, and freezes its graph until all are published, or until it's stopped, which takes it
 * back to editing.
 */
class CycleStore(
    private val dataSource: DataSource,
    private val messageRows: MessageRows = MessageRows(),
) {
  /** The person's cycle, with its graph; a new one being edited if they have none. */
  fun current(owner: String): CycleView = dataSource.transaction { connection ->
    val (id, state) = cycleOf(connection, owner)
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
    val tasks =
        connection.query(
            """
            SELECT t.id, t.title, t.stage,
              (SELECT j.state FROM jobs j WHERE j.task_id = t.id ORDER BY j.id DESC LIMIT 1)
                AS state
            FROM tasks t WHERE t.cycle_id = ? ORDER BY t.created_at, t.id
            """,
            id,
        ) {
          val taskId = it.getObject("id", UUID::class.java)
          TaskNode(
              taskId,
              it.getString("title"),
              it.getString("stage"),
              it.getString("state"),
              dependencies[taskId].orEmpty(),
          )
        }
    CycleView(id, state, tasks)
  }

  /** Adds a draft task to the person's cycle being edited, submitting to a branch of its own. */
  fun addTask(owner: String, draft: TaskDraft): CycleResult = dataSource.transaction { connection ->
    val (cycle, state) = cycleOf(connection, owner)
    if (state != "editing") return@transaction CycleResult.WrongState(frozen)
    val repositories =
        listedRepositories(connection, draft.repositories).getOrElse {
          return@transaction CycleResult.Invalid(it.message.orEmpty())
        }

    val id = UUID.randomUUID()
    connection.update(
        """
        INSERT INTO tasks (id, owner, cycle_id, title, description, branch, ai_review, human_review,
          stage)
        VALUES (?, ?, ?, '', '', ?, false, false, ?)
        """,
        id,
        owner,
        cycle,
        "codefarm/task-${id.toString().take(branchIdLength)}",
        Stage.Draft.id,
    )
    writeDraft(connection, id, draft.copy(repositories = repositories))
    CycleResult.Done(id)
  }

  /** Changes a draft task of the person's cycle being edited. */
  fun editTask(owner: String, id: UUID, draft: TaskDraft): CycleResult =
      editing(owner, id) { connection ->
        listedRepositories(connection, draft.repositories)
            .fold(
                {
                  writeDraft(connection, id, draft.copy(repositories = it))
                  CycleResult.Done(id)
                },
                { CycleResult.Invalid(it.message.orEmpty()) },
            )
      }

  /** Has a draft task of the person's cycle being edited depend on [dependsOn], of the same. */
  fun setDependencies(owner: String, id: UUID, dependsOn: List<UUID>): CycleResult =
      editing(owner, id) { connection ->
        val cycle =
            connection
                .query("SELECT cycle_id FROM tasks WHERE id = ?", id) {
                  it.getObject(1, UUID::class.java)
                }
                .single()
        connection.update("DELETE FROM task_dependencies WHERE task_id = ?", id)
        for (dependency in dependsOn.distinct()) {
          val inCycle =
              connection
                  .query("SELECT 1 FROM tasks WHERE id = ? AND cycle_id = ?", dependency, cycle) {
                    true
                  }
                  .isNotEmpty()
          if (!inCycle)
              return@editing CycleResult.Invalid("It may depend only on tasks of its cycle")
          if (dependsOnTransitively(connection, dependency, id)) {
            return@editing CycleResult.Invalid(
                "That would make the tasks depend on each other in a loop"
            )
          }
          connection.update(
              "INSERT INTO task_dependencies (task_id, depends_on) VALUES (?, ?)",
              id,
              dependency,
          )
        }
        CycleResult.Done(id)
      }

  /** Deletes a task of the person's cycle being edited. */
  fun deleteTask(owner: String, id: UUID): CycleResult = dataSource.transaction { connection ->
    when (cycleStateOf(connection, owner, id)) {
      null -> CycleResult.NotFound
      "editing" -> {
        connection.update("DELETE FROM tasks WHERE id = ?", id)
        CycleResult.Done()
      }
      else -> CycleResult.WrongState(frozen)
    }
  }

  /**
   * Runs the person's cycle being edited: starts each draft whose dependencies are published, the
   * rest waiting for theirs, and freezes the graph.
   */
  fun run(owner: String): CycleResult = dataSource.transaction { connection ->
    val (cycle, state) = cycleOf(connection, owner)
    if (state != "editing")
        return@transaction CycleResult.WrongState("The cycle isn't being edited")

    val drafts =
        connection.query(
            "SELECT id FROM tasks WHERE cycle_id = ? AND stage = 'draft' ORDER BY created_at, id",
            cycle,
        ) {
          it.getObject(1, UUID::class.java)
        }
    if (drafts.isEmpty()) return@transaction CycleResult.Invalid("Add a task to run first")

    connection.update("UPDATE cycles SET state = 'running' WHERE id = ?", cycle)
    for (task in drafts) {
      if (isUnblocked(connection, task)) start(connection, task, messageRows)
      else enter(connection, task, Stage.Waiting)
    }
    CycleResult.Done(cycle)
  }

  /**
   * Stops the person's running cycle: stops its tasks' jobs, and takes the cycle back to editing,
   * its tasks that weren't published back to drafts, which carry on where they left off when it
   * runs again.
   */
  fun stop(owner: String): CycleResult = dataSource.transaction { connection ->
    val (cycle, state) = cycleOf(connection, owner)
    if (state != "running") return@transaction CycleResult.WrongState("The cycle isn't running")

    connection.update(
        """
        UPDATE jobs SET state = 'cancelled', partial = NULL, step = NULL, updated_at = now()
        WHERE state IN $activeStates AND task_id IN (SELECT id FROM tasks WHERE cycle_id = ?)
        """,
        cycle,
    )
    connection.update(
        "UPDATE tasks SET stage = 'draft' WHERE cycle_id = ? AND stage <> 'published'",
        cycle,
    )
    connection.update("UPDATE cycles SET state = 'editing' WHERE id = ?", cycle)
    CycleResult.Done(cycle)
  }

  /** Starts a new cycle, to edit, once the person's cycle is done. */
  fun next(owner: String): CycleResult = dataSource.transaction { connection ->
    val (_, state) = cycleOf(connection, owner)
    if (state != "done") return@transaction CycleResult.WrongState("The cycle isn't done")
    CycleResult.Done(newCycle(connection, owner))
  }

  /**
   * Runs [block] on a draft task of the person's cycle being edited, rolling back what it wrote if
   * it answers anything but done.
   */
  private fun editing(
      owner: String,
      id: UUID,
      block: (Connection) -> CycleResult,
  ): CycleResult =
      try {
        dataSource.transaction { connection ->
          val stage =
              connection
                  .query("SELECT stage FROM tasks WHERE id = ? AND owner = ?", id, owner) {
                    it.getString(1)
                  }
                  .singleOrNull()
          when {
            stage == null -> CycleResult.NotFound
            cycleStateOf(connection, owner, id) != "editing" -> CycleResult.WrongState(frozen)
            stage != Stage.Draft.id ->
                CycleResult.WrongState("A task that was published can't change")
            else -> block(connection).also { if (it !is CycleResult.Done) throw Rejected(it) }
          }
        }
      } catch (rejected: Rejected) {
        rejected.result
      }

  /** Ends an edit, rolling back what it wrote. */
  private class Rejected(val result: CycleResult) : RuntimeException()
}
