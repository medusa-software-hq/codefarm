package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID
import software.medusa.codefarm.backend.storage.TaskStore

@Serdeable data class Feedback(val content: String)

/**
 * The person's tasks, as their cycle runs them: what each did, and what the person asks of it.
 * Feedback, trying again and approving queue a job, which the worker runs; the browser reads the
 * task again to follow it.
 */
@Controller("/impl/api/tasks")
@ExecuteOn(TaskExecutors.BLOCKING)
class TaskController(private val store: TaskStore, private val workerWake: WorkerWake) {
  @Get("/{id}")
  fun get(request: HttpRequest<*>, id: UUID): HttpResponse<*> =
      store.task(request.owner, id)?.let { HttpResponse.ok(it) } ?: taskNotFound()

  /** Has the agent work on the task again, at any stage, with the person's feedback. */
  @Post("/{id}/feedback")
  fun feedback(request: HttpRequest<*>, id: UUID, @Body feedback: Feedback): HttpResponse<*> {
    val content = feedback.content.trim()
    problemWith(content)?.let {
      return badRequest(it)
    }

    return queued(store.addFeedback(request.owner, id, content))
  }

  /** Does the task's stage again, e.g. after its job failed. */
  @Post("/{id}/retry")
  fun retry(request: HttpRequest<*>, id: UUID): HttpResponse<*> =
      queued(store.retry(request.owner, id), "There's nothing to do again")

  /** Approves the work submitted on a task waiting for the person's review, to publish it. */
  @Post("/{id}/approve")
  fun approve(request: HttpRequest<*>, id: UUID): HttpResponse<*> =
      queued(store.approve(request.owner, id), "The task isn't waiting for your review")

  @Post("/{id}/cancel")
  fun cancel(request: HttpRequest<*>, id: UUID): HttpResponse<*> {
    store.cancel(request.owner, id)
    return HttpResponse.noContent<Any>()
  }

  private fun queued(
      result: TaskStore.QueueResult,
      wrongStage: String = "The task can't do that now",
  ): HttpResponse<*> =
      when (result) {
        TaskStore.QueueResult.Queued -> {
          workerWake.wake()
          HttpResponse.accepted<Any>()
        }
        TaskStore.QueueResult.NotFound -> taskNotFound()
        TaskStore.QueueResult.Busy -> conflict("The task is running")
        TaskStore.QueueResult.WrongStage -> conflict(wrongStage)
      }
}
