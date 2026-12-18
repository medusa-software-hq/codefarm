package software.medusa.codefarm.backend.web_api

import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import software.medusa.codefarm.backend.core.UuidSerializer
import software.medusa.codefarm.backend.domain_logic.ListRunItemsOutcome
import software.medusa.codefarm.backend.domain_logic.ObserveRunOutcome
import software.medusa.codefarm.backend.domain_logic.RunItemDump
import software.medusa.codefarm.backend.domain_logic.RunService

/** [id] names a run of any owner: an attempt, an inquiry or an AI review round. */
@Serializable
data class ListRunItemsRequest(
    @Serializable(with = UuidSerializer::class) val id: UUID,
    val afterIndex: Int = -1,
)

@Serializable data class ListRunItemsResponse(val items: List<RunItemDump>)

@Serializable data class ObserveRunRequest(@Serializable(with = UuidSerializer::class) val id: UUID)

private const val noSuchRunMessage = "There is no such run."

fun Route.runMethods(service: RunService) {
  rpc("listRunItems") { caller, request: ListRunItemsRequest ->
    when (val outcome = service.listRunItems(caller, request.id, request.afterIndex)) {
      is ListRunItemsOutcome.Listed -> ok(ListRunItemsResponse(outcome.items))
      ListRunItemsOutcome.NoSuchRun ->
          error(HttpStatusCode.NotFound, "no_such_run", noSuchRunMessage)
    }
  }

  // A "changed" event whenever the run may have new items, and at once on connecting
  post("observeRun") {
    val caller = call.caller ?: return@post
    val request = call.receiveRequest<ObserveRunRequest>() ?: return@post
    when (val outcome = withContext(Dispatchers.IO) { service.observeRun(caller, request.id) }) {
      ObserveRunOutcome.NoSuchRun ->
          call.respondError(HttpStatusCode.NotFound, "no_such_run", noSuchRunMessage)
      is ObserveRunOutcome.Observing -> call.respondChanges(outcome.changes)
    }
  }
}
