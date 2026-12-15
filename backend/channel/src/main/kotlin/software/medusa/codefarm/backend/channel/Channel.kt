package software.medusa.codefarm.backend.channel

import java.time.Instant
import kotlinx.coroutines.flow.Flow
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.RunId

/**
 * Says "something changed, read again" after a commit. A signal carries no data, and may be lost or
 * repeated: Postgres stays the source of truth.
 */
interface ChangeHerald {
  fun announceCycleChange(id: CycleId)

  fun announceRunChange(id: RunId)

  fun announceCiChange(commit: CommitHash)
}

/** Hears what the [ChangeHerald] says. */
interface ChangeLookout {
  /** Emits once on subscribing, then whenever the cycle may have changed. */
  fun watchCycle(id: CycleId): Flow<Unit>

  /** Emits once on subscribing, then whenever the run may have new items. */
  fun watchRun(id: RunId): Flow<Unit>

  /** Emits once on subscribing, then whenever the commit's CI state may have changed. */
  fun watchCi(commit: CommitHash): Flow<Unit>
}

/** Wakes the worker when a job is created, so it never polls. */
interface JobBell {
  fun ring()

  /** Returns on the next ring or at [until], if any. Remembers a ring nobody was waiting for. */
  suspend fun awaitRing(until: Instant?)
}
