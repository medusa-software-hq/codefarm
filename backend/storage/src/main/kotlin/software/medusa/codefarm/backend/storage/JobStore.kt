package software.medusa.codefarm.backend.storage

import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.serialization.json.Json
import org.jooq.JSONB
import org.jooq.impl.DSL
import software.medusa.codefarm.backend.core.JobId
import software.medusa.codefarm.backend.core.LeaseLostException
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.storage.jooq.Tables.JOBS

/** A job a worker holds, under a lease: [claim] proves it, and expires with it. */
data class StoredJobClaim(val id: JobId, val claim: UUID, val job: WorkJob, val tries: Int)

/** A job that stopped being retried, for an operator to look at. */
data class StoredStuckJob(val id: JobId, val job: WorkJob, val lastError: String?)

/** All background work. Knows nothing about the domain: descriptions name entities by ID. */
class JobStore(private val maxTries: Int = defaultMaxTries) {
  /** Adds a job, in the transaction of the fact that needs it. */
  fun enqueue(tx: Transaction, job: WorkJob): JobId {
    val id = JobId(newUuid())
    tx.dsl
        .insertInto(JOBS)
        .set(JOBS.ID, id.value)
        .set(JOBS.DESCRIPTION, JSONB.valueOf(json.encodeToString(WorkJob.serializer(), job)))
        .execute()
    return id
  }

  /**
   * Claims the oldest job that is due, not held, and still retried, for [lease]; null if there is
   * none. Workers skip the rows others are claiming, rather than waiting for them.
   */
  fun claim(tx: Transaction, lease: Duration): StoredJobClaim? {
    val now = DSL.currentOffsetDateTime()
    val record =
        tx.dsl
            .selectFrom(JOBS)
            .where(
                JOBS.FINISHED_AT.isNull,
                JOBS.TRIES.lt(maxTries),
                JOBS.RETRY_AT.isNull.or(JOBS.RETRY_AT.le(now)),
                JOBS.LEASE_UNTIL.isNull.or(JOBS.LEASE_UNTIL.lt(now)),
            )
            .orderBy(JOBS.CREATED_AT, JOBS.ID)
            .limit(1)
            .forUpdate()
            .skipLocked()
            .fetchOne() ?: return null

    val claim = newUuid()
    tx.dsl
        .update(JOBS)
        .set(JOBS.CLAIM, claim)
        .set(JOBS.LEASE_UNTIL, offsetNow().plus(lease))
        .where(JOBS.ID.eq(record.id))
        .execute()
    return StoredJobClaim(JobId(record.id), claim, jobOf(record.description), record.tries)
  }

  /**
   * Locks the job's row while the claim holds, so a write in the same transaction is the holder's;
   * throws if the lease was lost.
   */
  fun checkHeld(tx: Transaction, claim: StoredJobClaim) {
    tx.dsl.select(JOBS.ID).from(JOBS).where(heldBy(claim)).forUpdate().fetchOne()
        ?: throw LeaseLostException(claim.id)
  }

  /** Extends the lease; false if it was lost. */
  fun renew(tx: Transaction, claim: StoredJobClaim, lease: Duration): Boolean =
      tx.dsl
          .update(JOBS)
          .set(JOBS.LEASE_UNTIL, offsetNow().plus(lease))
          .where(heldBy(claim))
          .execute() == 1

  /** Ends the job, in the transaction of its result; throws if the lease was lost. */
  fun finish(tx: Transaction, claim: StoredJobClaim) {
    val updated =
        tx.dsl
            .update(JOBS)
            .set(JOBS.FINISHED_AT, offsetNow())
            .setNull(JOBS.CLAIM)
            .setNull(JOBS.LEASE_UNTIL)
            .where(heldBy(claim))
            .execute()
    if (updated == 0) throw LeaseLostException(claim.id)
  }

  /**
   * Gives the job back after a failure, to be tried again at [retryAt]; past the limit of tries it
   * isn't, and is stuck. False if the lease was lost, and another worker may hold it.
   */
  fun fail(tx: Transaction, claim: StoredJobClaim, error: String, retryAt: Instant): Boolean =
      tx.dsl
          .update(JOBS)
          .set(JOBS.TRIES, JOBS.TRIES.plus(1))
          .set(JOBS.RETRY_AT, retryAt.atOffset(ZoneOffset.UTC))
          .set(JOBS.LAST_ERROR, error)
          .setNull(JOBS.CLAIM)
          .setNull(JOBS.LEASE_UNTIL)
          .where(heldBy(claim))
          .execute() == 1

  /** Gives the job back without counting a try, as a worker stops: the next one needn't wait. */
  fun release(tx: Transaction, claim: StoredJobClaim) {
    tx.dsl.update(JOBS).setNull(JOBS.CLAIM).setNull(JOBS.LEASE_UNTIL).where(heldBy(claim)).execute()
  }

  /** When the next job that isn't due now will be: a retry, or a lease that expires. */
  fun nextDueAt(tx: ReadTransaction): Instant? {
    val now = DSL.currentOffsetDateTime()
    val unfinished = JOBS.FINISHED_AT.isNull.and(JOBS.TRIES.lt(maxTries))
    val retry =
        tx.dsl
            .select(DSL.min(JOBS.RETRY_AT))
            .from(JOBS)
            .where(unfinished, JOBS.RETRY_AT.gt(now))
            .fetchOne()
            ?.value1()
    val lease =
        tx.dsl
            .select(DSL.min(JOBS.LEASE_UNTIL))
            .from(JOBS)
            .where(unfinished, JOBS.LEASE_UNTIL.gt(now))
            .fetchOne()
            ?.value1()
    return listOfNotNull(retry, lease).minOrNull()?.toInstant()
  }

  /** The jobs that stopped being retried. They should be few, so all are read. */
  fun listStuckJobs(tx: ReadTransaction): List<StoredStuckJob> =
      tx.dsl.selectFrom(JOBS).where(JOBS.FINISHED_AT.isNull, JOBS.TRIES.ge(maxTries)).fetch {
        StoredStuckJob(JobId(it.id), jobOf(it.description), it.lastError)
      }

  private fun heldBy(claim: StoredJobClaim) =
      JOBS.ID.eq(claim.id.value).and(JOBS.CLAIM.eq(claim.claim))

  private companion object {
    const val defaultMaxTries = 8
  }
}

private val json = Json { ignoreUnknownKeys = true }

private fun jobOf(description: JSONB): WorkJob =
    json.decodeFromString(WorkJob.serializer(), description.data())

private fun offsetNow(): OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC)
