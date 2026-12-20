package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Controller
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import java.util.UUID
import software.medusa.codefarm.backend.service.api.controllers.TasksController
import software.medusa.codefarm.backend.service.api.models.Created
import software.medusa.codefarm.backend.service.api.models.Dependencies
import software.medusa.codefarm.backend.service.api.models.Feedback
import software.medusa.codefarm.backend.service.api.models.Task
import software.medusa.codefarm.backend.service.api.models.TaskForm
import software.medusa.codefarm.backend.storage.Reviews
import software.medusa.codefarm.backend.storage.TaskDraft
import software.medusa.codefarm.backend.storage.TaskGraphStore
import software.medusa.codefarm.backend.storage.TaskStore

private const val titleLength = 60

/** The most repositories a task may work on. */
private const val maxRepositories = 5

private const val noSuchTask = "There's no such task"

/** [title], or failing that the first line of [description], within a title's length. */
private fun titleOf(title: String, description: String): String {
  val line = title.trim().ifEmpty { description.trim().lineSequence().first() }
  return if (line.length > titleLength) "${line.take(titleLength)}…" else line
}

/** The draft a form describes; one that isn't valid is refused. */
private fun draftOf(form: TaskForm): TaskDraft {
  val description = form.description.trim()
  val repositories = form.repositories.orEmpty().map { it.trim() }.distinctBy { it.lowercase() }
  val problem =
      problemWith(description)
          ?: when {
            repositories.isEmpty() -> "Pick the repositories it works on"
            repositories.size > maxRepositories ->
                "A task may work on at most $maxRepositories repositories"
            else -> null
          }
  problem?.let { throw badRequest(it) }

  return TaskDraft(
      titleOf(form.title, description),
      description,
      repositories,
      Reviews(ai = form.aiReview, human = form.humanReview),
  )
}

/**
 * The person's tasks. While their cycle's graph can change (a draft cycle's, or the current one's
 * while it's edited), they add, change, connect and delete draft tasks. As it runs, they follow
 * what each did, and ask things of it: feedback, trying again and approving queue a job, which the
 * worker runs; the browser reads the task again to follow it.
 */
@Controller(apiPath)
@ExecuteOn(TaskExecutors.BLOCKING)
class TaskController(
    private val store: TaskStore,
    private val graph: TaskGraphStore,
    private val workerWake: WorkerWake,
) : TasksController {
  override fun addTask(taskForm: TaskForm, id: UUID): HttpResponse<Created> =
      createdBy(graph.addTask(currentOwner(), id, draftOf(taskForm)), "There's no such cycle")

  override fun getTask(id: UUID): HttpResponse<Task> =
      store.task(currentOwner(), id)?.let { HttpResponse.ok(it.toApi()) } ?: throw taskNotFound()

  override fun editTask(taskForm: TaskForm, id: UUID): HttpResponse<Unit> =
      doneBy(graph.editTask(currentOwner(), id, draftOf(taskForm)), noSuchTask)

  override fun deleteTask(id: UUID): HttpResponse<Unit> =
      doneBy(graph.deleteTask(currentOwner(), id), noSuchTask)

  override fun setDependencies(dependencies: Dependencies, id: UUID): HttpResponse<Unit> =
      doneBy(graph.setDependencies(currentOwner(), id, dependencies.dependsOn), noSuchTask)

  /** Has the agent work on the task again, at any stage, with the person's feedback. */
  override fun sendFeedback(feedback: Feedback, id: UUID): HttpResponse<Unit> {
    val content = feedback.content.trim()
    problemWith(content)?.let { throw badRequest(it) }

    return queued(store.addFeedback(currentOwner(), id, content))
  }

  override fun retryTask(id: UUID): HttpResponse<Unit> =
      queued(store.retry(currentOwner(), id), "There's nothing to do again")

  override fun approveTask(id: UUID): HttpResponse<Unit> =
      queued(store.approve(currentOwner(), id), "The task isn't waiting for your review")

  override fun cancelTask(id: UUID): HttpResponse<Unit> {
    store.cancel(currentOwner(), id)
    return HttpResponse.noContent()
  }

  private fun queued(
      result: TaskStore.QueueResult,
      wrongStage: String = "The task can't do that now",
  ): HttpResponse<Unit> =
      when (result) {
        TaskStore.QueueResult.Queued -> {
          workerWake.wake()
          HttpResponse.accepted()
        }
        TaskStore.QueueResult.NotFound -> throw taskNotFound()
        TaskStore.QueueResult.Busy -> throw conflict("The task is running")
        TaskStore.QueueResult.WrongStage -> throw conflict(wrongStage)
      }
}
