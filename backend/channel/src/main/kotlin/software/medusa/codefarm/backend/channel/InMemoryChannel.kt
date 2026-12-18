package software.medusa.codefarm.backend.channel

import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.withTimeoutOrNull
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.RunId

/**
 * The herald and the lookout of one process: on their own where everything runs in it, or fed by
 * [PostgresChannel] with what other processes announce.
 */
class InMemoryChannel : ChangeHerald, ChangeLookout {
  private sealed interface Change {
    data class Cycle(val id: CycleId) : Change

    data class Run(val id: RunId) : Change

    data class Ci(val commit: CommitHash) : Change

    /** Anything may have changed, as after signals may have been lost. */
    data object Any : Change
  }

  private val changes = MutableSharedFlow<Change>(extraBufferCapacity = bufferCapacity)

  override fun announceCycleChange(id: CycleId) {
    changes.tryEmit(Change.Cycle(id))
  }

  override fun announceRunChange(id: RunId) {
    changes.tryEmit(Change.Run(id))
  }

  override fun announceCiChange(commit: CommitHash) {
    changes.tryEmit(Change.Ci(commit))
  }

  /** Tells every watcher to read again, as when signals may have been lost. */
  fun announceEverything() {
    changes.tryEmit(Change.Any)
  }

  override fun watchCycle(id: CycleId) = watch(Change.Cycle(id))

  override fun watchRun(id: RunId) = watch(Change.Run(id))

  override fun watchCi(commit: CommitHash) = watch(Change.Ci(commit))

  private fun watch(change: Change): Flow<Unit> =
      changes
          // Not onStart, which would leave a gap between the first emission and the subscription
          .onSubscription { emit(change) }
          .filter { it == change || it == Change.Any }
          .map {}
          // A slow reader gets one signal, not a backlog
          .conflate()

  private companion object {
    const val bufferCapacity = 1024
  }
}

/** The job bell of one process: on its own, or rung by [PostgresChannel] for other processes. */
class InMemoryJobBell : JobBell {
  // Holds at most one ring that nobody was waiting for
  private val rings = Channel<Unit>(Channel.CONFLATED)

  override fun ring() {
    rings.trySend(Unit)
  }

  override suspend fun awaitRing(until: Instant?) {
    if (until == null) {
      rings.receive()
    } else {
      val wait = Duration.between(Instant.now(), until).toMillis()
      if (wait > 0) withTimeoutOrNull(wait) { rings.receive() } else rings.tryReceive()
    }
  }
}
