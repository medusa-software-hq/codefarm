package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Delete
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID
import software.medusa.codefarm.backend.storage.Reviews
import software.medusa.codefarm.backend.storage.TaskDraft
import software.medusa.codefarm.backend.storage.TaskStore
import software.medusa.codefarm.backend.storage.TaskSummary

/**
 * A task to create: what to do, the reviews its work goes through before it's published, and the
 * tasks it depends on, whose work it waits for and builds on.
 */
@Serdeable
data class NewTask(
    val description: String,
    val aiReview: Boolean = false,
    val humanReview: Boolean = false,
    val dependsOn: List<UUID> = emptyList(),
)

@Serdeable data class Feedback(val content: String)

@Serdeable data class Created(val id: UUID)

@Serdeable data class ApiError(val error: String)

/** Keeps a description or feedback within what the model reads. */
private const val maxTextLength = 100_000

private const val titleLength = 60

/** The most repositories a task may work on. */
private const val maxRepositories = 5

/** A repository on GitHub, as linked to: `github.com/<owner>/<name>`. */
private val repositoryLinkPattern =
    Regex("""github\.com/([A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)/([A-Za-z0-9._-]+)""")

/** A task named after its description's first line. */
private fun titleOf(description: String): String {
  val firstLine = description.trim().lineSequence().first()
  return if (firstLine.length > titleLength) "${firstLine.take(titleLength)}…" else firstLine
}

/**
 * The repositories a description links to, as `owner/name`, in the order it first does. Until
 * Codefarm knows projects, this is how a task names what it works on.
 */
fun repositoriesIn(description: String): List<String> =
    repositoryLinkPattern
        .findAll(description)
        .map { "${it.groupValues[1]}/${it.groupValues[2].removeSuffix(".git").trimEnd('.')}" }
        .distinctBy { it.lowercase() }
        .toList()

/**
 * The person's tasks. Creating one, or giving feedback on it, queues a job of its agent's work,
 * which the worker runs in a sandbox of the job's own, followed by the reviews the task asks for
 * and publishing; the browser reads the task again to follow it.
 */
@Controller("/impl/api/tasks")
@ExecuteOn(TaskExecutors.BLOCKING)
class TaskController(private val store: TaskStore, private val workerWake: WorkerWake) {
  @Get fun list(request: HttpRequest<*>): List<TaskSummary> = store.tasks(request.owner)

  @Post
  fun create(request: HttpRequest<*>, @Body task: NewTask): HttpResponse<*> {
    val description = task.description.trim()
    val repositories = repositoriesIn(description)
    val problem =
        problemWith(description)
            ?: when {
              repositories.isEmpty() ->
                  "Link the repositories to work on, like https://github.com/owner/name"
              repositories.size > maxRepositories ->
                  "A task may work on at most $maxRepositories repositories"
              else -> null
            }
    problem?.let {
      return HttpResponse.badRequest(ApiError(it))
    }

    val id =
        store.create(
            request.owner,
            TaskDraft(
                titleOf(description),
                description,
                repositories,
                Reviews(ai = task.aiReview, human = task.humanReview),
                task.dependsOn,
            ),
        ) ?: return HttpResponse.badRequest(ApiError("It depends on a task that isn't there"))
    workerWake.wake()
    return HttpResponse.created(Created(id))
  }

  @Get("/{id}")
  fun get(request: HttpRequest<*>, id: UUID): HttpResponse<*> =
      store.task(request.owner, id)?.let { HttpResponse.ok(it) } ?: notFound()

  /** Has the agent work on the task again, at any stage, with the person's feedback. */
  @Post("/{id}/feedback")
  fun feedback(request: HttpRequest<*>, id: UUID, @Body feedback: Feedback): HttpResponse<*> {
    val content = feedback.content.trim()
    problemWith(content)?.let {
      return HttpResponse.badRequest(ApiError(it))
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

  /** Deletes a task, which may start tasks that waited for it. */
  @Delete("/{id}")
  fun delete(request: HttpRequest<*>, id: UUID): HttpResponse<*> {
    if (!store.delete(request.owner, id)) return notFound()
    workerWake.wake()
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
        TaskStore.QueueResult.NotFound -> notFound()
        TaskStore.QueueResult.Busy ->
            HttpResponse.status<ApiError>(HttpStatus.CONFLICT).body(ApiError("The task is running"))
        TaskStore.QueueResult.WrongStage ->
            HttpResponse.status<ApiError>(HttpStatus.CONFLICT).body(ApiError(wrongStage))
      }

  private fun notFound() = HttpResponse.notFound(ApiError("There's no such task"))

  private fun problemWith(text: String): String? =
      when {
        text.isBlank() -> "The text is empty"
        text.length > maxTextLength -> "The text is too long"
        else -> null
      }
}

/** Whose tasks a request is about: its caller's, as IAP names them. */
private val HttpRequest<*>.owner: String
  get() = checkNotNull(caller) { "CallerFilter lets no request through without a caller" }.subject
