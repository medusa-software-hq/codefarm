package software.medusa.codefarm.backend.web_api

import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import kotlinx.serialization.Serializable
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.domain_logic.CreateTaskOutcome
import software.medusa.codefarm.backend.domain_logic.DeleteTaskOutcome
import software.medusa.codefarm.backend.domain_logic.SetTaskDependenciesOutcome
import software.medusa.codefarm.backend.domain_logic.TaskForm
import software.medusa.codefarm.backend.domain_logic.TaskFormProblem
import software.medusa.codefarm.backend.domain_logic.TaskService
import software.medusa.codefarm.backend.domain_logic.UpdateTaskOutcome

@Serializable
data class CreateTaskRequest(
    val cycleId: CycleId,
    val title: String,
    val spec: String,
    val repositories: List<RepositoryName>,
)

@Serializable data class CreateTaskResponse(val id: TaskId)

@Serializable
data class UpdateTaskRequest(
    val id: TaskId,
    val title: String,
    val spec: String,
    val repositories: List<RepositoryName>,
)

@Serializable class UpdateTaskResponse

@Serializable data class DeleteTaskRequest(val id: TaskId)

@Serializable class DeleteTaskResponse

@Serializable data class SetTaskDependenciesRequest(val id: TaskId, val dependsOn: List<TaskId>)

@Serializable class SetTaskDependenciesResponse

private fun noSuchCycle() =
    error(HttpStatusCode.NotFound, "no_such_cycle", "There is no such cycle.")

private fun noSuchTask() = error(HttpStatusCode.NotFound, "no_such_task", "There is no such task.")

private fun cycleNotEditable(state: CycleState) =
    error(
        HttpStatusCode.Conflict,
        "cycle_not_editable",
        "The cycle is $state: its graph can change only while it's a draft or stopped.",
    )

private fun taskStarted() =
    error(HttpStatusCode.Conflict, "task_started", "The task has started, so it can't change.")

private fun invalidForm(problem: TaskFormProblem) =
    when (problem) {
      TaskFormProblem.EmptySpec ->
          error(HttpStatusCode.BadRequest, "empty_spec", "Say what the task should do.")
      TaskFormProblem.NoRepositories ->
          error(HttpStatusCode.BadRequest, "no_repositories", "Pick a repository to work on.")
      is TaskFormProblem.TooManyRepositories ->
          error(
              HttpStatusCode.BadRequest,
              "too_many_repositories",
              "A task works on at most ${problem.max} repositories.",
          )
      is TaskFormProblem.DuplicateRepository ->
          error(
              HttpStatusCode.BadRequest,
              "duplicate_repository",
              "${problem.name.value} is listed twice.",
          )
      is TaskFormProblem.UnknownRepository ->
          error(
              HttpStatusCode.BadRequest,
              "unknown_repository",
              "${problem.name.value} isn't on Codefarm's list.",
          )
    }

// Long only for mapping each outcome of each method, which the compiler checks is exhaustive
@Suppress("CyclomaticComplexMethod")
fun Route.taskMethods(service: TaskService) {
  rpc("createTask") { caller, request: CreateTaskRequest ->
    val form = TaskForm(request.title, request.spec, request.repositories)
    when (val outcome = service.createTask(caller, request.cycleId, form)) {
      is CreateTaskOutcome.Created -> ok(CreateTaskResponse(outcome.id))
      CreateTaskOutcome.NoSuchCycle -> noSuchCycle()
      is CreateTaskOutcome.CycleNotEditable -> cycleNotEditable(outcome.state)
      is CreateTaskOutcome.InvalidForm -> invalidForm(outcome.problem)
    }
  }

  rpc("updateTask") { caller, request: UpdateTaskRequest ->
    val form = TaskForm(request.title, request.spec, request.repositories)
    when (val outcome = service.updateTask(caller, request.id, form)) {
      UpdateTaskOutcome.Updated -> ok(UpdateTaskResponse())
      UpdateTaskOutcome.NoSuchTask -> noSuchTask()
      is UpdateTaskOutcome.CycleNotEditable -> cycleNotEditable(outcome.state)
      UpdateTaskOutcome.TaskStarted -> taskStarted()
      is UpdateTaskOutcome.InvalidForm -> invalidForm(outcome.problem)
    }
  }

  rpc("deleteTask") { caller, request: DeleteTaskRequest ->
    when (val outcome = service.deleteTask(caller, request.id)) {
      DeleteTaskOutcome.Deleted -> ok(DeleteTaskResponse())
      DeleteTaskOutcome.NoSuchTask -> noSuchTask()
      is DeleteTaskOutcome.CycleNotEditable -> cycleNotEditable(outcome.state)
      DeleteTaskOutcome.TaskStarted -> taskStarted()
    }
  }

  rpc("setTaskDependencies") { caller, request: SetTaskDependenciesRequest ->
    when (val outcome = service.setTaskDependencies(caller, request.id, request.dependsOn)) {
      SetTaskDependenciesOutcome.Set -> ok(SetTaskDependenciesResponse())
      SetTaskDependenciesOutcome.NoSuchTask -> noSuchTask()
      is SetTaskDependenciesOutcome.CycleNotEditable -> cycleNotEditable(outcome.state)
      SetTaskDependenciesOutcome.TaskStarted -> taskStarted()
      is SetTaskDependenciesOutcome.NoSuchDependency ->
          error(
              HttpStatusCode.BadRequest,
              "no_such_dependency",
              "A task it would depend on isn't in its cycle.",
          )
      SetTaskDependenciesOutcome.WouldCycle ->
          error(HttpStatusCode.Conflict, "would_cycle", "The task would end up waiting for itself.")
    }
  }
}
