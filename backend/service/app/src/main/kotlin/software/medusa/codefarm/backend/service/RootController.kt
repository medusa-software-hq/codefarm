package software.medusa.codefarm.backend.service

import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Value
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Produces
import io.micronaut.http.server.util.HttpHostResolver
import software.medusa.codefarm.backend.service.api.controllers.RootController as GeneratedRootController
import software.medusa.codefarm.backend.service.api.models.Root

/** The path the service answers the API at; the Gateway rewrites the API's paths to it. */
const val apiPath = "/impl/api"

/** The property that says where the API's root is, as programs reach it, where it's served. */
internal const val apiRootPathProperty = "codefarm.api.root-path"

/** Where the service keeps the API's OpenAPI document, which its controllers are generated from. */
private const val documentResource = "openapi/api.yaml"

/** The document's servers, as written: relative to wherever it's served from. */
private const val relativeServers = "servers:\n  - url: /\n"

/** The paths anyone may call, without a key: where the document is, and the document itself. */
internal val openPaths = setOf(apiPath, "$apiPath/", "$apiPath/openapi.yaml")

/**
 * Where programs find the API: its root names its OpenAPI document, which it serves too, each with
 * full URLs, as the caller reached them. Served only at the API's port for programs.
 */
@Controller(apiPath)
@Requires(property = apiRootPathProperty)
class RootController(
    private val hostResolver: HttpHostResolver,
    @param:Value("\${$apiRootPathProperty}") private val rootPath: String,
) : GeneratedRootController {
  private val document =
      checkNotNull(javaClass.classLoader.getResource(documentResource)) {
            "The OpenAPI document isn't in the service's resources"
          }
          .readText()
          .also {
            check(relativeServers in it) { "The OpenAPI document's servers aren't relative" }
          }

  /** The API's root, as the caller of the request being handled reached it. */
  private fun rootUrl(): String = hostResolver.resolve(currentRequest()) + rootPath

  override fun getRoot(): HttpResponse<Root> = HttpResponse.ok(Root("${rootUrl()}openapi.yaml"))

  /** The document, its server the API's root as the caller reached it. */
  @Get("/openapi.yaml")
  @Produces("application/yaml")
  fun document(): String =
      document.replace(relativeServers, "servers:\n  - url: ${rootUrl().removeSuffix("/")}\n")
}
