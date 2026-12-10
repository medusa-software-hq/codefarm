package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Delete
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.serde.annotation.Serdeable
import software.medusa.codefarm.backend.storage.Repository
import software.medusa.codefarm.backend.storage.RepositoryResult
import software.medusa.codefarm.backend.storage.RepositoryStore

/** A repository to list, as `owner/name` on GitHub. */
@Serdeable data class RepositoryForm(val name: String)

/** A repository's name on GitHub: `owner/name`. */
private val repositoryNamePattern =
    Regex("""[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?/[A-Za-z0-9._-]{1,100}""")

/** Whether [name] is a repository's name on GitHub, as `owner/name`. */
internal fun isRepositoryName(name: String): Boolean =
    repositoryNamePattern.matches(name) && name.substringAfter('/') !in setOf(".", "..")

/**
 * The repositories Codefarm's tasks may work on, which the person lists, and takes off the list;
 * each task picks the ones it works on from it.
 */
@Controller("/impl/api/repositories")
@ExecuteOn(TaskExecutors.BLOCKING)
class RepositoryController(private val store: RepositoryStore) {
  @Get fun list(): List<Repository> = store.list()

  @Post
  fun add(@Body form: RepositoryForm): HttpResponse<*> {
    val name = form.name.trim()
    if (!isRepositoryName(name)) return badRequest("Name the repository as owner/name")
    return answer(store.add(name))
  }

  @Delete("/{owner}/{name}")
  fun remove(owner: String, name: String): HttpResponse<*> = answer(store.remove("$owner/$name"))

  private fun answer(result: RepositoryResult): HttpResponse<*> =
      when (result) {
        RepositoryResult.Done -> HttpResponse.noContent<Any>()
        RepositoryResult.NotFound ->
            HttpResponse.notFound(ApiError("There's no such repository listed"))
        is RepositoryResult.Refused -> conflict(result.reason)
      }
}
