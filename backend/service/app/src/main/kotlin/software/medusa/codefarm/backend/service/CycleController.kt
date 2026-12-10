package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Delete
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import java.util.UUID
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.CycleSummary

private const val noSuchCycle = "There's no such cycle"

/**
 * The person's sequence of cycles: the past ones, the current one, and drafts of those to come.
 * Running the current cycle starts its tasks as their dependencies are published, which the worker
 * does, and the browser reads the cycle again to follow it.
 */
@Controller("/impl/api/cycles")
@ExecuteOn(TaskExecutors.BLOCKING)
class CycleController(private val store: CycleStore, private val workerWake: WorkerWake) {
  @Get fun list(request: HttpRequest<*>): List<CycleSummary> = store.cycles(request.owner)

  /** Adds a draft cycle after the last. */
  @Post
  fun create(request: HttpRequest<*>): HttpResponse<*> =
      answerTo(store.create(request.owner), noSuchCycle)

  /** Starts the next cycle, once the current one isn't running. */
  @Post("/next")
  fun next(request: HttpRequest<*>): HttpResponse<*> =
      answerTo(store.next(request.owner), noSuchCycle)

  @Get("/{id}")
  fun get(request: HttpRequest<*>, id: UUID): HttpResponse<*> =
      store.cycle(request.owner, id)?.let { HttpResponse.ok(it) }
          ?: HttpResponse.notFound(ApiError(noSuchCycle))

  /** Deletes a draft cycle. */
  @Delete("/{id}")
  fun delete(request: HttpRequest<*>, id: UUID): HttpResponse<*> =
      answerTo(store.delete(request.owner, id), noSuchCycle)

  @Post("/{id}/run")
  fun run(request: HttpRequest<*>, id: UUID): HttpResponse<*> =
      answerTo(store.run(request.owner, id), noSuchCycle).also { workerWake.wake() }

  /** Stops the running cycle, taking it back to editing. */
  @Post("/{id}/stop")
  fun stop(request: HttpRequest<*>, id: UUID): HttpResponse<*> =
      answerTo(store.stop(request.owner, id), noSuchCycle)
}
