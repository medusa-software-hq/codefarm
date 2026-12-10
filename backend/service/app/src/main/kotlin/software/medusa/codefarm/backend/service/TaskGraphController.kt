package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Delete
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Put
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID
import software.medusa.codefarm.backend.storage.Reviews
import software.medusa.codefarm.backend.storage.TaskDraft
import software.medusa.codefarm.backend.storage.TaskGraphStore

/**
 * A draft task, as the person writes it: its title, named after its description's first line if
 * it's left blank, what to do, linking the repositories it works on, and the reviews its work goes
 * through before it's published.
 */
@Serdeable
data class TaskForm(
    val title: String = "",
    val description: String,
    val aiReview: Boolean = false,
    val humanReview: Boolean = false,
)

/** The tasks a task depends on. */
@Serdeable data class Dependencies(val dependsOn: List<UUID>)

private const val titleLength = 60

/** The most repositories a task may work on. */
private const val maxRepositories = 5

/** A repository on GitHub, as linked to: `github.com/<owner>/<name>`. */
private val repositoryLinkPattern =
    Regex("""github\.com/([A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)/([A-Za-z0-9._-]+)""")

/** [title], or failing that the first line of [description], within a title's length. */
private fun titleOf(title: String, description: String): String {
  val line = title.trim().ifEmpty { description.trim().lineSequence().first() }
  return if (line.length > titleLength) "${line.take(titleLength)}…" else line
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

/** The draft a form describes, or what's wrong with it. */
private fun draftOf(form: TaskForm): Result<TaskDraft> {
  val description = form.description.trim()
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
  return problem?.let { Result.failure(IllegalArgumentException(it)) }
      ?: Result.success(
          TaskDraft(
              titleOf(form.title, description),
              description,
              repositories,
              Reviews(ai = form.aiReview, human = form.humanReview),
          )
      )
}

private const val noSuchTask = "There's no such task"

/**
 * The graphs of the person's cycles that can change: a draft cycle's, or the current one's while
 * it's edited. They add, change, connect and delete draft tasks.
 */
@Controller("/impl/api")
@ExecuteOn(TaskExecutors.BLOCKING)
class TaskGraphController(private val store: TaskGraphStore) {
  @Post("/cycles/{cycle}/tasks")
  fun addTask(request: HttpRequest<*>, cycle: UUID, @Body form: TaskForm): HttpResponse<*> =
      draftOf(form)
          .fold(
              { answerTo(store.addTask(request.owner, cycle, it), "There's no such cycle") },
              { badRequest(it.message.orEmpty()) },
          )

  @Put("/tasks/{id}")
  fun editTask(request: HttpRequest<*>, id: UUID, @Body form: TaskForm): HttpResponse<*> =
      draftOf(form)
          .fold(
              { answerTo(store.editTask(request.owner, id, it), noSuchTask) },
              { badRequest(it.message.orEmpty()) },
          )

  @Put("/tasks/{id}/dependencies")
  fun setDependencies(
      request: HttpRequest<*>,
      id: UUID,
      @Body dependencies: Dependencies,
  ): HttpResponse<*> =
      answerTo(store.setDependencies(request.owner, id, dependencies.dependsOn), noSuchTask)

  @Delete("/tasks/{id}")
  fun deleteTask(request: HttpRequest<*>, id: UUID): HttpResponse<*> =
      answerTo(store.deleteTask(request.owner, id), noSuchTask)
}
