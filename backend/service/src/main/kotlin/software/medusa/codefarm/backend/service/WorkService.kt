package software.medusa.codefarm.backend.service

import java.time.Duration
import java.time.Instant
import software.medusa.codefarm.backend.core.JobId
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.JobStore
import software.medusa.codefarm.backend.storage.StoredJobClaim

/**
 * A job a worker holds. It plays the part for a worker that the caller plays for a controller:
 * every write the handler asks for checks it.
 */
class JobClaim internal constructor(internal val stored: StoredJobClaim) {
  val id: JobId
    get() = stored.id

  val job: WorkJob
    get() = stored.job

  /** How many times the job failed before. */
  val tries: Int
    get() = stored.tries
}

/** What job handlers call: claiming jobs, and later completing the work they do. */
class WorkService
internal constructor(
    private val db: Database,
    private val jobs: JobStore,
) {
  /** Claims the oldest due job for [lease]; null if there is none. */
  fun claimJob(lease: Duration): JobClaim? = db.transaction { tx ->
    jobs.claim(tx, lease)?.let(::JobClaim)
  }

  /** Extends the lease; false if it was lost, and the worker must drop the job. */
  fun renewLease(claim: JobClaim, lease: Duration): Boolean = db.transaction { tx ->
    jobs.renew(tx, claim.stored, lease)
  }

  /** Ends a job that turned out to have nothing to do, such as one whose entity is gone. */
  fun finishJob(claim: JobClaim) {
    db.transaction { tx -> jobs.finish(tx, claim.stored) }
  }

  /** Gives the job back after a failure, to be tried again after a backoff. */
  fun failJob(claim: JobClaim, error: String) {
    val retryAt = Instant.now().plus(backoffAfter(claim.tries))
    db.transaction { tx -> jobs.fail(tx, claim.stored, error.take(maxErrorLength), retryAt) }
  }

  /** Gives the job back as the worker stops, without counting a try. */
  fun releaseJob(claim: JobClaim) {
    db.transaction { tx -> jobs.release(tx, claim.stored) }
  }

  /** When the next job that isn't due now will be, if any. */
  fun nextDueAt(): Instant? = db.readSnapshot { tx -> jobs.nextDueAt(tx) }

  private companion object {
    const val maxErrorLength = 4000
  }
}

private val firstBackoff = Duration.ofSeconds(30)
private val maxBackoff = Duration.ofHours(1)
private const val maxBackoffDoublings = 7

/** 30s, 1 min, 2 min… doubling with each failure, up to an hour. */
internal fun backoffAfter(tries: Int): Duration =
    firstBackoff
        .multipliedBy(1L shl tries.coerceIn(0, maxBackoffDoublings))
        .coerceAtMost(maxBackoff)
