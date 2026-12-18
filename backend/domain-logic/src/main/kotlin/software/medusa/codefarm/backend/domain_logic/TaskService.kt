package software.medusa.codefarm.backend.domain_logic

import software.medusa.codefarm.backend.channel.ChangeHerald
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.PersonId
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.storage.AttemptStore
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.RepositoryStore
import software.medusa.codefarm.backend.storage.StoredCycle
import software.medusa.codefarm.backend.storage.StoredTaskDefinition
import software.medusa.codefarm.backend.storage.TaskStore
import software.medusa.codefarm.backend.storage.Transaction

/** What a person writes for a task; its title may be left blank, for its spec's first line. */
data class TaskForm(
    val title: String,
    val spec: String,
    /** In order. */
    val repositories: List<RepositoryName>,
)

/** Why a task's form can't be saved. */
sealed interface TaskFormProblem {
  data object EmptySpec : TaskFormProblem

  data object NoRepositories : TaskFormProblem

  data class TooManyRepositories(val max: Int) : TaskFormProblem

  data class DuplicateRepository(val name: RepositoryName) : TaskFormProblem

  /** Not on Codefarm's list. */
  data class UnknownRepository(val name: RepositoryName) : TaskFormProblem
}

sealed interface CreateTaskOutcome {
  data class Created(val id: TaskId) : CreateTaskOutcome

  data object NoSuchCycle : CreateTaskOutcome

  /** Its graph is frozen: the cycle is past, running or done. */
  data class CycleNotEditable(val state: CycleState) : CreateTaskOutcome

  data class InvalidForm(val problem: TaskFormProblem) : CreateTaskOutcome
}

sealed interface UpdateTaskOutcome {
  data object Updated : UpdateTaskOutcome

  data object NoSuchTask : UpdateTaskOutcome

  data class CycleNotEditable(val state: CycleState) : UpdateTaskOutcome

  /** Its initial attempt started, so its definition is frozen. */
  data object TaskStarted : UpdateTaskOutcome

  data class InvalidForm(val problem: TaskFormProblem) : UpdateTaskOutcome
}

sealed interface DeleteTaskOutcome {
  data object Deleted : DeleteTaskOutcome

  data object NoSuchTask : DeleteTaskOutcome

  data class CycleNotEditable(val state: CycleState) : DeleteTaskOutcome

  data object TaskStarted : DeleteTaskOutcome
}

sealed interface SetTaskDependenciesOutcome {
  data object Set : SetTaskDependenciesOutcome

  data object NoSuchTask : SetTaskDependenciesOutcome

  data class CycleNotEditable(val state: CycleState) : SetTaskDependenciesOutcome

  data object TaskStarted : SetTaskDependenciesOutcome

  /** Not a task of the same cycle. */
  data class NoSuchDependency(val id: TaskId) : SetTaskDependenciesOutcome

  /** The task would end up waiting for itself. */
  data object WouldCycle : SetTaskDependenciesOutcome
}

/** How many repositories one task may work on. */
const val maxTaskRepositories = 5

/** Tasks and the graph they form, while their cycle can be edited. */
class TaskService(
    private val db: Database,
    private val cycles: CycleStore,
    private val tasks: TaskStore,
    private val attempts: AttemptStore,
    private val repositories: RepositoryStore,
    private val herald: ChangeHerald,
) {
  /** Adds a task to a cycle whose graph can change. */
  fun createTask(caller: PersonId, cycleId: CycleId, form: TaskForm): CreateTaskOutcome =
      db.transaction { tx ->
        val cycle = cycles.lockCycle(tx, cycleId)
        when {
          cycle == null || cycle.owner != caller -> CreateTaskOutcome.NoSuchCycle
          !cycle.isEditable -> CreateTaskOutcome.CycleNotEditable(cycle.state)
          else ->
              when (val definition = definitionOf(tx, form)) {
                is Checked.Invalid -> CreateTaskOutcome.InvalidForm(definition.problem)
                is Checked.Valid -> {
                  val id = tasks.insertTask(tx, cycleId, definition.definition, ::branchOf)
                  tx.afterCommit { herald.announceCycleChange(cycleId) }
                  CreateTaskOutcome.Created(id)
                }
              }
        }
      }

  /** Changes what the person wrote for a task that hasn't started. */
  fun updateTask(caller: PersonId, id: TaskId, form: TaskForm): UpdateTaskOutcome =
      db.transaction { tx ->
        when (val access = editableTask(tx, caller, id)) {
          Access.NoSuchTask -> UpdateTaskOutcome.NoSuchTask
          is Access.CycleNotEditable -> UpdateTaskOutcome.CycleNotEditable(access.state)
          Access.TaskStarted -> UpdateTaskOutcome.TaskStarted
          is Access.Editable ->
              when (val definition = definitionOf(tx, form)) {
                is Checked.Invalid -> UpdateTaskOutcome.InvalidForm(definition.problem)
                is Checked.Valid -> {
                  tasks.updateTask(tx, id, definition.definition)
                  tx.afterCommit { herald.announceCycleChange(access.cycle.id) }
                  UpdateTaskOutcome.Updated
                }
              }
        }
      }

  /** Deletes a task that hasn't started, with its edges into the graph. */
  fun deleteTask(caller: PersonId, id: TaskId): DeleteTaskOutcome = db.transaction { tx ->
    when (val access = editableTask(tx, caller, id)) {
      Access.NoSuchTask -> DeleteTaskOutcome.NoSuchTask
      is Access.CycleNotEditable -> DeleteTaskOutcome.CycleNotEditable(access.state)
      Access.TaskStarted -> DeleteTaskOutcome.TaskStarted
      is Access.Editable -> {
        tasks.deleteTask(tx, id)
        tx.afterCommit { herald.announceCycleChange(access.cycle.id) }
        DeleteTaskOutcome.Deleted
      }
    }
  }

  /** Sets the tasks a task waits for, of the same cycle. */
  fun setTaskDependencies(
      caller: PersonId,
      id: TaskId,
      dependsOn: List<TaskId>,
  ): SetTaskDependenciesOutcome = db.transaction { tx ->
    when (val access = editableTask(tx, caller, id)) {
      Access.NoSuchTask -> SetTaskDependenciesOutcome.NoSuchTask
      is Access.CycleNotEditable -> SetTaskDependenciesOutcome.CycleNotEditable(access.state)
      Access.TaskStarted -> SetTaskDependenciesOutcome.TaskStarted
      is Access.Editable -> {
        val graph = tasks.listTasks(tx, access.cycle.id).associate { it.id to it.dependsOn.toSet() }
        val missing = dependsOn.firstOrNull { it !in graph }
        when {
          missing != null -> SetTaskDependenciesOutcome.NoSuchDependency(missing)
          closesLoop(graph + (id to dependsOn.toSet()), id) -> SetTaskDependenciesOutcome.WouldCycle
          else -> {
            tasks.setDependencies(tx, id, dependsOn.distinct())
            tx.afterCommit { herald.announceCycleChange(access.cycle.id) }
            SetTaskDependenciesOutcome.Set
          }
        }
      }
    }
  }

  private sealed interface Access {
    data object NoSuchTask : Access

    data class CycleNotEditable(val state: CycleState) : Access

    data object TaskStarted : Access

    data class Editable(val cycle: StoredCycle) : Access
  }

  private fun editableTask(tx: Transaction, caller: PersonId, id: TaskId): Access {
    val cycle = cycles.lockCycleOf(tx, id)
    return when {
      cycle == null || cycle.owner != caller -> Access.NoSuchTask
      !cycle.isEditable -> Access.CycleNotEditable(cycle.state)
      attempts.listAttempts(tx, cycle.id).any { it.taskId == id } -> Access.TaskStarted
      else -> Access.Editable(cycle)
    }
  }

  private sealed interface Checked {
    data class Valid(val definition: StoredTaskDefinition) : Checked

    data class Invalid(val problem: TaskFormProblem) : Checked
  }

  private fun definitionOf(tx: Transaction, form: TaskForm): Checked {
    val spec = form.spec.trim()
    val duplicate =
        form.repositories.groupBy { it.value.lowercase() }.values.firstOrNull { it.size > 1 }
    val problem =
        when {
          spec.isEmpty() -> TaskFormProblem.EmptySpec
          form.repositories.isEmpty() -> TaskFormProblem.NoRepositories
          form.repositories.size > maxTaskRepositories ->
              TaskFormProblem.TooManyRepositories(maxTaskRepositories)
          duplicate != null -> TaskFormProblem.DuplicateRepository(duplicate.first())
          else -> null
        }
    if (problem != null) return Checked.Invalid(problem)

    val ids =
        form.repositories.map { name ->
          repositories.findRepository(tx, name)?.id
              ?: return Checked.Invalid(TaskFormProblem.UnknownRepository(name))
        }
    return Checked.Valid(StoredTaskDefinition(titleOf(form.title, spec), spec, ids))
  }
}

/** Whether tasks of a cycle in this state can be added, changed and connected. */
internal val StoredCycle.isEditable: Boolean
  get() = state == CycleState.Draft || state == CycleState.Stopped

private const val maxDerivedTitleLength = 80

/** The title, or the spec's first line if it's blank. */
internal fun titleOf(title: String, spec: String): String =
    title.trim().ifEmpty {
      spec.lineSequence().first().trim().trimStart('#', ' ').take(maxDerivedTitleLength)
    }

private const val idSuffixLength = 8

/** The branch a task's work goes to, unique by its ID; it never changes. */
internal fun branchOf(id: TaskId): String =
    "codefarm/task-${id.value.toString().take(idSuffixLength)}"

/** Whether, in [graph] (each task's dependencies), [start] can reach itself. */
internal fun closesLoop(graph: Map<TaskId, Set<TaskId>>, start: TaskId): Boolean {
  val seen = mutableSetOf<TaskId>()
  val toVisit = ArrayDeque(graph[start].orEmpty())
  while (toVisit.isNotEmpty()) {
    val next = toVisit.removeFirst()
    if (next == start) return true
    if (seen.add(next)) toVisit.addAll(graph[next].orEmpty())
  }
  return false
}
