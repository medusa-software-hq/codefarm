package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Controller
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import software.medusa.codefarm.backend.service.api.controllers.RepositoriesController
import software.medusa.codefarm.backend.service.api.models.ListedRepository
import software.medusa.codefarm.backend.service.api.models.RepositoryForm
import software.medusa.codefarm.backend.storage.RepositoryResult
import software.medusa.codefarm.backend.storage.RepositoryStore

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
@Controller(apiPath)
@ExecuteOn(TaskExecutors.BLOCKING)
class RepositoryController(private val store: RepositoryStore) : RepositoriesController {
  override fun listRepositories(): HttpResponse<List<ListedRepository>> =
      HttpResponse.ok(store.list().map { it.toApi() })

  override fun addRepository(repositoryForm: RepositoryForm): HttpResponse<Unit> {
    val name = repositoryForm.name.trim()
    if (!isRepositoryName(name)) throw badRequest("Name the repository as owner/name")
    return answer(store.add(name))
  }

  override fun removeRepository(owner: String, name: String): HttpResponse<Unit> =
      answer(store.remove("$owner/$name"))

  private fun answer(result: RepositoryResult): HttpResponse<Unit> =
      when (result) {
        RepositoryResult.Done -> HttpResponse.noContent()
        RepositoryResult.NotFound -> throw notFound("There's no such repository listed")
        is RepositoryResult.Refused -> throw conflict(result.reason)
      }
}
