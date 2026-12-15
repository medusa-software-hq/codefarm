package software.medusa.codefarm.backend.api

import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.cacheControl
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.utils.io.writeStringUtf8
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.service.CycleDump
import software.medusa.codefarm.backend.service.CycleService
import software.medusa.codefarm.backend.service.CycleSummary
import software.medusa.codefarm.backend.service.DeleteCycleOutcome
import software.medusa.codefarm.backend.service.DumpCycleOutcome
import software.medusa.codefarm.backend.service.ObserveCycleOutcome
import software.medusa.codefarm.backend.service.RunCycleOutcome
import software.medusa.codefarm.backend.service.StartNextCycleOutcome
import software.medusa.codefarm.backend.service.StopCycleOutcome

@Serializable class SummarizeCyclesRequest

@Serializable data class SummarizeCyclesResponse(val cycleSummaries: List<CycleSummary>)

@Serializable data class DumpCycleRequest(val id: CycleId)

@Serializable data class DumpCycleResponse(val cycleDump: CycleDump)

@Serializable data class ObserveCycleRequest(val id: CycleId)

@Serializable class CreateCycleRequest

@Serializable data class CreateCycleResponse(val id: CycleId)

@Serializable data class DeleteCycleRequest(val id: CycleId)

@Serializable class DeleteCycleResponse

@Serializable data class RunCycleRequest(val id: CycleId)

@Serializable class RunCycleResponse

@Serializable data class StopCycleRequest(val id: CycleId)

@Serializable class StopCycleResponse

@Serializable class StartNextCycleRequest

@Serializable data class StartNextCycleResponse(val id: CycleId)

private fun noSuchCycle() =
    error(HttpStatusCode.NotFound, "no_such_cycle", "There is no such cycle.")

/** How often a stream says it's alive, under the load balancer's idle timeout. */
private val keepAliveInterval = 20.seconds

fun Route.cycleMethods(service: CycleService) {
  rpc("summarizeCycles") { caller, _: SummarizeCyclesRequest ->
    ok(SummarizeCyclesResponse(service.summarizeCycles(caller)))
  }

  rpc("dumpCycle") { caller, request: DumpCycleRequest ->
    when (val outcome = service.dumpCycle(caller, request.id)) {
      is DumpCycleOutcome.Dumped -> ok(DumpCycleResponse(outcome.dump))
      DumpCycleOutcome.NoSuchCycle -> noSuchCycle()
    }
  }

  rpc("createCycle") { caller, _: CreateCycleRequest ->
    ok(CreateCycleResponse(service.createCycle(caller)))
  }

  rpc("deleteCycle") { caller, request: DeleteCycleRequest ->
    when (val outcome = service.deleteCycle(caller, request.id)) {
      DeleteCycleOutcome.Deleted -> ok(DeleteCycleResponse())
      DeleteCycleOutcome.NoSuchCycle -> noSuchCycle()
      is DeleteCycleOutcome.NotDraft ->
          error(
              HttpStatusCode.Conflict,
              "cycle_not_draft",
              "The cycle is ${outcome.state}; only drafts can be deleted.",
          )
    }
  }

  rpc("startNextCycle") { caller, _: StartNextCycleRequest ->
    when (val outcome = service.startNextCycle(caller)) {
      is StartNextCycleOutcome.Started -> ok(StartNextCycleResponse(outcome.id))
      StartNextCycleOutcome.CurrentRunning ->
          error(HttpStatusCode.Conflict, "cycle_running", "Stop the current cycle first.")
    }
  }

  cycleRunMethods(service)
  observeCycleMethod(service)
}

/** Running and stopping the current cycle. */
private fun Route.cycleRunMethods(service: CycleService) {
  rpc("runCycle") { caller, request: RunCycleRequest ->
    when (val outcome = service.runCycle(caller, request.id)) {
      RunCycleOutcome.Started -> ok(RunCycleResponse())
      RunCycleOutcome.NoSuchCycle -> noSuchCycle()
      is RunCycleOutcome.NotStopped ->
          error(
              HttpStatusCode.Conflict,
              "cycle_not_stopped",
              "The cycle is ${outcome.state}, not stopped.",
          )
    }
  }

  rpc("stopCycle") { caller, request: StopCycleRequest ->
    when (val outcome = service.stopCycle(caller, request.id)) {
      StopCycleOutcome.Stopped -> ok(StopCycleResponse())
      StopCycleOutcome.NoSuchCycle -> noSuchCycle()
      is StopCycleOutcome.NotRunning ->
          error(
              HttpStatusCode.Conflict,
              "cycle_not_running",
              "The cycle is ${outcome.state}, not running.",
          )
    }
  }
}

private fun Route.observeCycleMethod(service: CycleService) {
  // Server-sent events over POST, read with fetch streaming: a "changed" event whenever the cycle
  // may have changed, and at once on connecting; the client calls dumpCycle on each
  post("observeCycle") {
    val caller = call.caller ?: return@post
    val request = call.receiveRequest<ObserveCycleRequest>() ?: return@post
    // Checked before the stream starts, as its 200 goes out first
    when (val outcome = withContext(Dispatchers.IO) { service.observeCycle(caller, request.id) }) {
      ObserveCycleOutcome.NoSuchCycle ->
          call.respondError(HttpStatusCode.NotFound, "no_such_cycle", "There is no such cycle.")
      is ObserveCycleOutcome.Observing -> {
        call.response.cacheControl(CacheControl.NoCache(null))
        call.response.header("X-Accel-Buffering", "no")
        call.response.header(HttpHeaders.Connection, "keep-alive")
        val keepAlive = flow {
          while (true) {
            delay(keepAliveInterval)
            emit(": alive\n\n")
          }
        }
        call.respondBytesWriter(ContentType.Text.EventStream) {
          merge(outcome.changes.map { "event: changed\ndata: {}\n\n" }, keepAlive).collect {
            writeStringUtf8(it)
            flush()
          }
        }
      }
    }
  }
}
