package software.medusa.codefarm.backend.service

import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import software.medusa.codefarm.backend.channel.ChangeHerald
import software.medusa.codefarm.backend.channel.ChangeLookout
import software.medusa.codefarm.backend.core.PersonId
import software.medusa.codefarm.backend.core.RunId
import software.medusa.codefarm.backend.core.RunItem
import software.medusa.codefarm.backend.core.TaskRunId
import software.medusa.codefarm.backend.storage.AttemptStore
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.JobStore
import software.medusa.codefarm.backend.storage.RunStore

/** A saved step of a run, at its run-local [index]. */
@Serializable
data class RunItemDump(
    val index: Int,
    val item: RunItem,
    @Serializable(with = InstantSerializer::class) val createdAt: Instant,
)

sealed interface ListRunItemsOutcome {
  data class Listed(val items: List<RunItemDump>) : ListRunItemsOutcome

  data object NoSuchRun : ListRunItemsOutcome
}

sealed interface ObserveRunOutcome {
  /** Emits once at once, then whenever the run may have new items. */
  data class Observing(val changes: Flow<Unit>) : ObserveRunOutcome

  data object NoSuchRun : ObserveRunOutcome
}

/** Runs' items: read by people, written by job handlers under their claim. */
class RunService
internal constructor(
    private val db: Database,
    private val runs: RunStore,
    private val attempts: AttemptStore,
    private val cycles: CycleStore,
    private val jobs: JobStore,
    private val herald: ChangeHerald,
    private val lookout: ChangeLookout,
) {
  /** The items of a task run the caller owns, after [afterIndex]. */
  fun listRunItems(caller: PersonId, id: TaskRunId, afterIndex: Int = -1): ListRunItemsOutcome =
      db.readSnapshot { tx ->
        val attempt = attempts.findAttemptOfRun(tx, id)
        val cycle =
            attempt?.let { attempts.findCycleOfAttempt(tx, it) }?.let { cycles.getCycle(tx, it) }
        if (cycle == null || cycle.owner != caller) {
          ListRunItemsOutcome.NoSuchRun
        } else {
          ListRunItemsOutcome.Listed(runs.listItems(tx, id.value, afterIndex).map { it.toDump() })
        }
      }

  /** Signals whenever a task run the caller owns may have new items. */
  fun observeRun(caller: PersonId, id: TaskRunId): ObserveRunOutcome =
      when (listRunItems(caller, id, afterIndex = Int.MAX_VALUE)) {
        ListRunItemsOutcome.NoSuchRun -> ObserveRunOutcome.NoSuchRun
        is ListRunItemsOutcome.Listed -> ObserveRunOutcome.Observing(lookout.watchRun(id))
      }

  /** All the run's items, for the handler driving it. */
  fun listItems(id: RunId): List<RunItemDump> = db.readSnapshot { tx ->
    runs.listItems(tx, id.value).map { it.toDump() }
  }

  /** Saves what the run produced; throws if the claim's lease was lost. */
  fun appendItems(claim: JobClaim, id: RunId, items: List<RunItem>) {
    db.transaction { tx ->
      jobs.checkHeld(tx, claim.stored)
      runs.appendItems(tx, id.value, items)
      tx.afterCommit { herald.announceRunChange(id) }
    }
  }
}

private fun software.medusa.codefarm.backend.storage.StoredRunItem.toDump() =
    RunItemDump(index, item, createdAt)
