package software.medusa.codefarm.backend.service

import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Delete
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID
import software.medusa.codefarm.backend.storage.ApiKeyOwner
import software.medusa.codefarm.backend.storage.ApiKeyResult
import software.medusa.codefarm.backend.storage.ApiKeyStore
import software.medusa.codefarm.backend.storage.ApiKeyView

/** A key to make, called [name] to tell it apart. */
@Serdeable data class ApiKeyForm(val name: String)

/** The property that's set where keys are managed: behind IAP, never at the API's port. */
internal const val manageApiKeysProperty = "codefarm.api-keys.manage"

private const val maxNameLength = 100

/**
 * The person's API keys, which programs call the API with, each acting as them. Served only behind
 * IAP, so a key can't make or revoke keys.
 */
@Controller("/impl/api/api-keys")
@Requires(property = manageApiKeysProperty, value = "true")
@ExecuteOn(TaskExecutors.BLOCKING)
class ApiKeyController(private val store: ApiKeyStore) {
  @Get fun list(request: HttpRequest<*>): List<ApiKeyView> = store.list(request.owner)

  /** Makes a key, answering with the key itself, which is shown this once. */
  @Post
  fun create(request: HttpRequest<*>, @Body form: ApiKeyForm): HttpResponse<*> {
    val name = form.name.trim()
    if (name.isEmpty()) return badRequest("Name the key")
    if (name.length > maxNameLength) return badRequest("The name is too long")

    val caller = checkNotNull(request.caller) { "CallerFilter lets no request through without one" }

    return when (val result = store.create(ApiKeyOwner(caller.subject, caller.email), name)) {
      is ApiKeyResult.Made -> HttpResponse.created(result.key)
      is ApiKeyResult.Refused -> conflict(result.reason)
    }
  }

  @Delete("/{id}")
  fun revoke(request: HttpRequest<*>, id: UUID): HttpResponse<*> =
      if (store.revoke(request.owner, id)) HttpResponse.noContent<Any>()
      else HttpResponse.notFound(ApiError("There's no such key"))
}
