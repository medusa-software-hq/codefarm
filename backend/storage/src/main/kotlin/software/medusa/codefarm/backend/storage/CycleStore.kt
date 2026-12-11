package software.medusa.codefarm.backend.storage

import com.fasterxml.jackson.annotation.JsonInclude
import io.micronaut.serde.annotation.Serdeable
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
    /** The repositories it works on, as `owner/name`, in order. */
    val repositories: List<String>,
    /**
     * What its job is doing now, in a few words, while it's queued or running: e.g. its worker's
     * step, the last line the agent is writing, or the tool it called last.
     */
    val activity: String?,
)

/** A cycle of the person's sequence, as its list shows it. */
@Serdeable
data class CycleSummary(
    val id: UUID,
    /** Where it is in the sequence, from 1. */
    val number: Int,
    /** `past`; `editing`, `running` or `done` for the current cycle; or `draft` for one to come. */
    val state: String,
    /** How many tasks it has. */
    val tasks: Int,
    /** How many of them were published. */
    val published: Int,
)

/** A cycle and its graph of tasks. */
// With its lists even when they're empty
@Serdeable
@JsonInclude(JsonInclude.Include.ALWAYS)
data class CycleView(
    val id: UUID,
    /** Where it is in the sequence, from 1. */
    val number: Int,
    /** As [CycleSummary.state] says. */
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

/** What came of changing a cycle or its graph. */
sealed interface CycleResult {
  /** Done, to the cycle or task [id] if it's about one. */
  data class Done(val id: UUID? = null) : CycleResult

  data object NotFound : CycleResult

  /** The cycle isn't in the state this needs, e.g. it runs, and its graph is frozen. */
  data class WrongState(val reason: String) : CycleResult

  /** It would break the graph or the sequence, as [reason] says. */
  data class Invalid(val reason: String) : CycleResult
}

/**
 * The people's cycles. Each person has a sequence of them: the past ones, the current one, and
 * drafts of those to come. A draft cycle, or the current one while it's edited, has a graph of
 * draft tasks that [TaskGraphStore] changes. Only the current cycle runs: running it starts the
 * tasks whose dependencies are published, and freezes its graph until all are published, or until
 * it's stopped, which takes it back to editing. Once it's not running, starting the next cycle
 * makes it past, and the first draft current.
 */
class CycleStore(
    private val dataSource: DataSource,
    private val messageRows: MessageRows = MessageRows(),
) {
  /** The person's cycles, in order; with one to edit if they have none. */
  fun cycles(owner: String): List<CycleSummary> = dataSource.transaction { connection ->
    currentCycleOf(connection, owner)
    connection
        .query(
            """
            SELECT c.id, c.state, count(t.id) AS tasks,
              count(t.id) FILTER (WHERE t.stage = 'published') AS published
            FROM cycles c LEFT JOIN tasks t ON t.cycle_id = c.id
            WHERE c.owner = ? GROUP BY c.id ORDER BY c.position
            """,
            owner,
        ) {
          Triple(it.getObject("id", UUID::class.java), it.getString("state"), it.getInt("tasks")) to
              it.getInt("published")
        }
        .mapIndexed { index, (cycle, published) ->
          CycleSummary(cycle.first, index + 1, cycle.second, cycle.third, published)
        }
  }

  /** The person's cycle [id], with its graph. */
  fun cycle(owner: String, id: UUID): CycleView? = dataSource.snapshot { connection ->
    val cycle =
        connection
            .query(
                """
                SELECT state,
                  (SELECT count(*) FROM cycles o WHERE o.owner = c.owner AND o.position <= c.position)
                    AS number
                FROM cycles c WHERE id = ? AND owner = ?
                """,
                id,
                owner,
            ) {
              it.getString("state") to it.getInt("number")
            }
            .singleOrNull() ?: return@snapshot null
    CycleView(id, cycle.second, cycle.first, tasksOf(connection, id))
  }

  /** Adds a draft cycle after the person's last, to plan what comes after the current one. */
  fun create(owner: String): CycleResult = dataSource.transaction { connection ->
    currentCycleOf(connection, owner)
    CycleResult.Done(newCycle(connection, owner, CycleStates.draft))
  }

  /** Deletes a draft cycle of the person's, with its tasks. */
  fun delete(owner: String, id: UUID): CycleResult = dataSource.transaction { connection ->
    when (cycleStateOf(connection, owner, id)) {
      null -> CycleResult.NotFound
      CycleStates.draft -> {
        connection.update("DELETE FROM cycles WHERE id = ?", id)
        CycleResult.Done()
      }
      else -> CycleResult.WrongState("Only a draft cycle can be deleted")
    }
  }

  /**
   * Runs the person's current cycle being edited: starts each draft whose dependencies are
   * published, the rest waiting for theirs, and freezes the graph.
   */
  fun run(owner: String, id: UUID): CycleResult = dataSource.transaction { connection ->
    val (current, state) = currentCycleOf(connection, owner)
    when {
      cycleStateOf(connection, owner, id) == null -> return@transaction CycleResult.NotFound
      current != id -> return@transaction CycleResult.WrongState("Only the current cycle runs")
      state != CycleStates.editing ->
          return@transaction CycleResult.WrongState("The cycle isn't being edited")
    }

    val drafts =
        connection.query(
            "SELECT id FROM tasks WHERE cycle_id = ? AND stage = 'draft' ORDER BY created_at, id",
            id,
        ) {
          it.getObject(1, UUID::class.java)
        }
    if (drafts.isEmpty()) return@transaction CycleResult.Invalid("Add a task to run first")

    connection.update("UPDATE cycles SET state = 'running' WHERE id = ?", id)
    for (task in drafts) {
      if (isUnblocked(connection, task)) start(connection, task, messageRows)
      else enter(connection, task, Stage.Waiting)
    }
    CycleResult.Done(id)
  }

  /** Stops the person's running cycle, taking it back to editing, as [stopTasks] says. */
  fun stop(owner: String, id: UUID): CycleResult = dataSource.transaction { connection ->
    when (cycleStateOf(connection, owner, id)) {
      null -> CycleResult.NotFound
      CycleStates.running -> {
        stopTasks(connection, id)
        connection.update("UPDATE cycles SET state = 'editing' WHERE id = ?", id)
        CycleResult.Done(id)
      }
      else -> CycleResult.WrongState("The cycle isn't running")
    }
  }

  /**
   * Starts the person's next cycle, unless the current one runs: the current one becomes past, its
   * tasks that weren't published left in it, unfinished; their first draft cycle becomes current,
   * or a new one if they have none.
   */
  fun next(owner: String): CycleResult = dataSource.transaction { connection ->
    val (current, state) = currentCycleOf(connection, owner)
    if (state == CycleStates.running) {
      return@transaction CycleResult.WrongState("Stop the cycle before starting the next")
    }
    connection.update("UPDATE cycles SET state = 'past' WHERE id = ?", current)

    val next =
        connection
            .query(
                """
                SELECT id FROM cycles WHERE owner = ? AND state = 'draft'
                ORDER BY position LIMIT 1
                """,
                owner,
            ) {
              it.getObject(1, UUID::class.java)
            }
            .singleOrNull()
    if (next == null) {
      CycleResult.Done(newCycle(connection, owner, CycleStates.editing))
    } else {
      connection.update("UPDATE cycles SET state = 'editing' WHERE id = ?", next)
      CycleResult.Done(next)
    }
  }
}
