package software.medusa.codefarm.backend.service

import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Controller
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import java.util.UUID
import software.medusa.codefarm.backend.service.api.controllers.CyclesController
import software.medusa.codefarm.backend.service.api.models.Created
import software.medusa.codefarm.backend.service.api.models.Cycle
import software.medusa.codefarm.backend.service.api.models.CycleSummary
import software.medusa.codefarm.backend.storage.CycleStore

private const val noSuchCycle = "There's no such cycle"

/**
 * The person's sequence of cycles: the past ones, the current one, and drafts of those to come.
 * Running the current cycle starts its tasks as their dependencies are published, which the worker
 * does, and the browser reads the cycle again to follow it.
 */
@Controller(apiPath)
@ExecuteOn(TaskExecutors.BLOCKING)
class CycleController(private val store: CycleStore, private val workerWake: WorkerWake) :
    CyclesController {
  override fun listCycles(): HttpResponse<List<CycleSummary>> =
      HttpResponse.ok(store.cycles(currentOwner()).map { it.toApi() })

  override fun createCycle(): HttpResponse<Created> =
      createdBy(store.create(currentOwner()), noSuchCycle)

  override fun nextCycle(): HttpResponse<Created> =
      createdBy(store.next(currentOwner()), noSuchCycle)

  override fun getCycle(id: UUID): HttpResponse<Cycle> =
      store.cycle(currentOwner(), id)?.let { HttpResponse.ok(it.toApi()) }
          ?: throw notFound(noSuchCycle)

  override fun deleteCycle(id: UUID): HttpResponse<Unit> =
      doneBy(store.delete(currentOwner(), id), noSuchCycle)

  override fun runCycle(id: UUID): HttpResponse<Unit> {
    val result = store.run(currentOwner(), id)
    workerWake.wake()
    return doneBy(result, noSuchCycle)
  }

  override fun stopCycle(id: UUID): HttpResponse<Unit> =
      doneBy(store.stop(currentOwner(), id), noSuchCycle)
}
