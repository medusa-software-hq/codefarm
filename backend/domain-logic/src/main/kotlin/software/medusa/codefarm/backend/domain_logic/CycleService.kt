package software.medusa.codefarm.backend.domain_logic

import kotlinx.coroutines.flow.Flow
import software.medusa.codefarm.backend.channel.ChangeHerald
import software.medusa.codefarm.backend.channel.ChangeLookout
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.PersonId
import software.medusa.codefarm.backend.storage.AttemptStore
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.InquiryStore
import software.medusa.codefarm.backend.storage.JobStore
import software.medusa.codefarm.backend.storage.ReadTransaction
import software.medusa.codefarm.backend.storage.ReviewStore
import software.medusa.codefarm.backend.storage.TaskStore

sealed interface DumpCycleOutcome {
  data class Dumped(val dump: CycleDump) : DumpCycleOutcome

  data object NoSuchCycle : DumpCycleOutcome
}

sealed interface ObserveCycleOutcome {
  /** Emits once at once, then whenever the cycle may have changed. */
  data class Observing(val changes: Flow<Unit>) : ObserveCycleOutcome

  data object NoSuchCycle : ObserveCycleOutcome
}

sealed interface DeleteCycleOutcome {
  data object Deleted : DeleteCycleOutcome

  data object NoSuchCycle : DeleteCycleOutcome

  /** Only drafts of cycles to come can be deleted. */
  data class NotDraft(val state: CycleState) : DeleteCycleOutcome
}

sealed interface StartNextCycleOutcome {
  data class Started(val id: CycleId) : StartNextCycleOutcome

  /** The current cycle must be stopped first. */
  data object CurrentRunning : StartNextCycleOutcome
}

sealed interface RunCycleOutcome {
  data object Started : RunCycleOutcome

  data object NoSuchCycle : RunCycleOutcome

  /** Only the current cycle, while it's stopped, can be run. */
  data class NotStopped(val state: CycleState) : RunCycleOutcome
}

sealed interface StopCycleOutcome {
  data object Stopped : StopCycleOutcome

  data object NoSuchCycle : StopCycleOutcome

  data class NotRunning(val state: CycleState) : StopCycleOutcome
}

/** A person's cycles: their summaries and dumps, and the sequence they form. */
class CycleService
internal constructor(
    private val db: Database,
    private val cycles: CycleStore,
    private val tasks: TaskStore,
    private val attempts: AttemptStore,
    private val reviews: ReviewStore,
    private val inquiries: InquiryStore,
    private val jobs: JobStore,
    private val chain: TaskChain,
    private val herald: ChangeHerald,
    private val lookout: ChangeLookout,
) {
  /** The person's cycles, in order, with a few counts. */
  fun summarizeCycles(caller: PersonId): List<CycleSummary> = db.readSnapshot { tx ->
    cycles.listCycles(tx, caller).map { cycle ->
      summarizeCycle(cycle, readRecords(tx, cycle.id, withStuckJobs = false))
    }
  }

  /** One cycle whole. */
  fun dumpCycle(caller: PersonId, id: CycleId): DumpCycleOutcome = db.readSnapshot { tx ->
    val cycle = cycles.getCycle(tx, id)
    if (cycle == null || cycle.owner != caller) {
      DumpCycleOutcome.NoSuchCycle
    } else {
      DumpCycleOutcome.Dumped(assembleCycleDump(cycle, readRecords(tx, id, withStuckJobs = true)))
    }
  }

  private fun readRecords(tx: ReadTransaction, id: CycleId, withStuckJobs: Boolean) =
      CycleRecords(
          tasks = tasks.listTasks(tx, id),
          attempts = attempts.listAttempts(tx, id),
          aiReviewRounds = reviews.listAiReviewRounds(tx, id),
          humanReviews = reviews.listHumanReviews(tx, id),
          inquiries = inquiries.listInquiries(tx, id),
          stuckJobs =
              if (withStuckJobs) jobs.listStuckJobs(tx).map { it.job }.toSet() else emptySet(),
      )

  /** Signals whenever the cycle may have changed; checked before the stream starts. */
  fun observeCycle(caller: PersonId, id: CycleId): ObserveCycleOutcome {
    val cycle = db.readSnapshot { tx -> cycles.getCycle(tx, id) }
    if (cycle == null || cycle.owner != caller) return ObserveCycleOutcome.NoSuchCycle
    return ObserveCycleOutcome.Observing(lookout.watchCycle(id))
  }

  /** Runs the current cycle: its graph freezes, and every task that is ready starts. */
  fun runCycle(caller: PersonId, id: CycleId): RunCycleOutcome = db.transaction { tx ->
    val cycle = cycles.lockCycle(tx, id)
    when {
      cycle == null || cycle.owner != caller -> RunCycleOutcome.NoSuchCycle
      cycle.state != CycleState.Stopped -> RunCycleOutcome.NotStopped(cycle.state)
      else -> {
        cycles.setState(tx, id, CycleState.Running)
        chain.startReadyTasks(tx, id)
        tx.afterCommit { herald.announceCycleChange(id) }
        RunCycleOutcome.Started
      }
    }
  }

  /**
   * Stops the current cycle, so no new task starts and its graph can be edited again. Tasks that
   * started carry on.
   */
  fun stopCycle(caller: PersonId, id: CycleId): StopCycleOutcome = db.transaction { tx ->
    val cycle = cycles.lockCycle(tx, id)
    when {
      cycle == null || cycle.owner != caller -> StopCycleOutcome.NoSuchCycle
      cycle.state != CycleState.Running -> StopCycleOutcome.NotRunning(cycle.state)
      else -> {
        cycles.setState(tx, id, CycleState.Stopped)
        tx.afterCommit { herald.announceCycleChange(id) }
        StopCycleOutcome.Stopped
      }
    }
  }

  /** Adds a draft cycle after the last, to plan what comes after the current one. */
  fun createCycle(caller: PersonId): CycleId = db.transaction { tx ->
    val sequence = cycles.lockCycles(tx, caller)
    cycles.insertCycle(tx, caller, position = sequence.size + 1, state = CycleState.Draft)
  }

  /** Deletes a draft cycle, with its tasks; the ones after it move up. */
  fun deleteCycle(caller: PersonId, id: CycleId): DeleteCycleOutcome = db.transaction { tx ->
    val cycle = cycles.lockCycles(tx, caller).firstOrNull { it.id == id }
    when {
      cycle == null -> DeleteCycleOutcome.NoSuchCycle
      cycle.state != CycleState.Draft -> DeleteCycleOutcome.NotDraft(cycle.state)
      else -> {
        cycles.deleteCycle(tx, id)
        cycles.closeGap(tx, caller, cycle.position)
        tx.afterCommit { herald.announceCycleChange(id) }
        DeleteCycleOutcome.Deleted
      }
    }
  }

  /**
   * Makes the current cycle past, with any task that wasn't published left unfinished in it, and
   * the first draft, or a new cycle, current.
   */
  fun startNextCycle(caller: PersonId): StartNextCycleOutcome = db.transaction { tx ->
    val sequence = cycles.lockCycles(tx, caller)
    val current = sequence.firstOrNull { it.state.isCurrent }
    if (current?.state == CycleState.Running) {
      StartNextCycleOutcome.CurrentRunning
    } else {
      if (current != null) cycles.setState(tx, current.id, CycleState.Past)
      val draft = sequence.firstOrNull { it.state == CycleState.Draft }
      val next =
          if (draft != null) {
            cycles.setState(tx, draft.id, CycleState.Stopped)
            draft.id
          } else {
            cycles.insertCycle(tx, caller, sequence.size + 1, CycleState.Stopped)
          }
      tx.afterCommit {
        current?.let { herald.announceCycleChange(it.id) }
        herald.announceCycleChange(next)
      }
      StartNextCycleOutcome.Started(next)
    }
  }
}
