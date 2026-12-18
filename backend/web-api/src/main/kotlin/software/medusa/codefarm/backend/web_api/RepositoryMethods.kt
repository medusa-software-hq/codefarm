package software.medusa.codefarm.backend.web_api

import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import kotlinx.serialization.Serializable
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.domain_logic.AddRepositoryOutcome
import software.medusa.codefarm.backend.domain_logic.RemoveRepositoryOutcome
import software.medusa.codefarm.backend.domain_logic.RepositoryDump
import software.medusa.codefarm.backend.domain_logic.RepositoryService

@Serializable class DumpRepositoriesRequest

@Serializable data class DumpRepositoriesResponse(val repositoryDumps: List<RepositoryDump>)

/** [name] as the person typed it: checked here, rather than refused as a malformed request. */
@Serializable data class AddRepositoryRequest(val name: String)

@Serializable class AddRepositoryResponse

@Serializable data class RemoveRepositoryRequest(val name: RepositoryName)

@Serializable class RemoveRepositoryResponse

fun Route.repositoryMethods(service: RepositoryService) {
  rpc("dumpRepositories") { _, _: DumpRepositoriesRequest ->
    ok(DumpRepositoriesResponse(service.dumpRepositories()))
  }

  rpc("addRepository") { _, request: AddRepositoryRequest ->
    val name = RepositoryName.parse(request.name)
    if (name == null) {
      error(HttpStatusCode.BadRequest, "invalid_repository_name", "Name it as owner/name.")
    } else {
      when (service.addRepository(name)) {
        AddRepositoryOutcome.Added -> ok(AddRepositoryResponse())
        AddRepositoryOutcome.AlreadyAdded ->
            error(HttpStatusCode.Conflict, "already_added", "${name.value} is already listed.")
      }
    }
  }

  rpc("removeRepository") { _, request: RemoveRepositoryRequest ->
    when (service.removeRepository(request.name)) {
      RemoveRepositoryOutcome.Removed -> ok(RemoveRepositoryResponse())
      RemoveRepositoryOutcome.NoSuchRepository ->
          error(HttpStatusCode.NotFound, "no_such_repository", "It isn't listed.")
      RemoveRepositoryOutcome.InUse ->
          error(
              HttpStatusCode.Conflict,
              "repository_in_use",
              "A task that wasn't published works on it.",
          )
    }
  }
}
