package software.medusa.codefarm.backend.storage

import java.sql.Connection
import java.util.UUID
import javax.sql.DataSource

private const val frozen = "Only a draft cycle, or the current one while it's edited, can change"

/**
 * The graphs of the people's cycles that can change: a draft cycle's, or the current one's while
 * it's edited. Their tasks are drafts, which the person adds, changes, connects and deletes.
 */
class TaskGraphStore(private val dataSource: DataSource) {
  /** Adds a draft task to the person's cycle [cycle], submitting to a branch of its own. */
  fun addTask(owner: String, cycle: UUID, draft: TaskDraft): CycleResult =
      dataSource.transaction { connection ->
        lockCycles(connection, owner)
        when (cycleStateOf(connection, owner, cycle)) {
          null -> CycleResult.NotFound
          !in CycleStates.editable -> CycleResult.WrongState(frozen)
          else -> {
            val repositories =
                listedRepositories(connection, draft.repositories).getOrElse {
                  return@transaction CycleResult.Invalid(it.message.orEmpty())
                }
            val id = UUID.randomUUID()
            connection.update(
                """
                INSERT INTO tasks (id, owner, cycle_id, title, description, branch, ai_review,
                  human_review, stage)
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
        }
      }

  /** Changes a draft task. */
  fun editTask(owner: String, id: UUID, draft: TaskDraft): CycleResult =
      editing(owner, id) { connection, _ ->
        listedRepositories(connection, draft.repositories)
            .fold(
                {
                  writeDraft(connection, id, draft.copy(repositories = it))
                  CycleResult.Done(id)
                },
                { CycleResult.Invalid(it.message.orEmpty()) },
            )
      }

  /** Has a draft task depend on [dependsOn], of the same cycle. */
  fun setDependencies(owner: String, id: UUID, dependsOn: List<UUID>): CycleResult =
      editing(owner, id) { connection, cycle ->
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

  /** Deletes a task of a cycle whose graph can change. */
  fun deleteTask(owner: String, id: UUID): CycleResult = dataSource.transaction { connection ->
    lockCycles(connection, owner)
    when (cycleOfTask(connection, owner, id)?.second) {
      null -> CycleResult.NotFound
      in CycleStates.editable -> {
        connection.update("DELETE FROM tasks WHERE id = ?", id)
        CycleResult.Done()
      }
      else -> CycleResult.WrongState(frozen)
    }
  }

  /**
   * Runs [block] on a draft task of a cycle whose graph can change, given its cycle, rolling back
   * what it wrote if it answers anything but done.
   */
  private fun editing(
      owner: String,
      id: UUID,
      block: (Connection, UUID) -> CycleResult,
  ): CycleResult =
      try {
        dataSource.transaction { connection ->
          lockCycles(connection, owner)
          val cycle = cycleOfTask(connection, owner, id)
          val stage =
              connection
                  .query("SELECT stage FROM tasks WHERE id = ?", id) { it.getString(1) }
                  .singleOrNull()
          when {
            cycle == null -> CycleResult.NotFound
            cycle.second !in CycleStates.editable -> CycleResult.WrongState(frozen)
            stage != Stage.Draft.id ->
                CycleResult.WrongState("A task that was published can't change")
            else ->
                block(connection, cycle.first).also {
                  if (it !is CycleResult.Done) throw Rejected(it)
                }
          }
        }
      } catch (rejected: Rejected) {
        rejected.result
      }

  /** Ends an edit, rolling back what it wrote. */
  private class Rejected(val result: CycleResult) : RuntimeException()
}
