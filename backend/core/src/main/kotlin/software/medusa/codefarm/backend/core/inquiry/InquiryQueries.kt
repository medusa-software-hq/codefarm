package software.medusa.codefarm.backend.core.inquiry

import java.util.UUID
import kotlin.time.Duration
import kotlin.time.toJavaDuration
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.types.DayToSecond
import software.medusa.codefarm.backend.core.storage.jooq.Tables.INQUIRIES

/** The inquiries in the database, each method within its caller's transaction. */
internal object InquiryQueries {
  private val isLeased = INQUIRIES.LEASE_UNTIL.gt(DSL.currentOffsetDateTime())

  private val isUnfinished = INQUIRIES.ANSWER.isNull.and(INQUIRIES.FAILED_AT.isNull)

  /** Nobody is on it: it waits, or its worker stopped renewing the lease. */
  private val isUnattended =
      isUnfinished.and(
          INQUIRIES.LEASE_UNTIL.isNull.or(INQUIRIES.LEASE_UNTIL.le(DSL.currentOffsetDateTime()))
      )

  private fun isHeldBy(claim: InquiryClaim) =
      INQUIRIES.ID.eq(claim.inquiryId.value).and(INQUIRIES.LEASE_ID.eq(claim.leaseId))

  /** By the database's clock, which all workers share. */
  private fun leaseEnd(leaseDuration: Duration) =
      DSL.currentOffsetDateTime().add(DayToSecond.valueOf(leaseDuration.toJavaDuration()))

  fun insert(dslContext: DSLContext, inquiryId: InquiryId, question: String) {
    dslContext
        .insertInto(INQUIRIES)
        .set(INQUIRIES.ID, inquiryId.value)
        .set(INQUIRIES.QUESTION, question)
        .execute()
  }

  /** The latest [limit] inquiries, newest first. */
  fun list(dslContext: DSLContext, limit: Int): List<Inquiry> {
    val isInProgress = DSL.field(isLeased)
    return dslContext
        .select(INQUIRIES.asterisk(), isInProgress)
        .from(INQUIRIES)
        .orderBy(INQUIRIES.ASKED_AT.desc(), INQUIRIES.ID)
        .limit(limit)
        .fetch { record ->
          val answer = record[INQUIRIES.ANSWER]
          Inquiry(
              id = InquiryId(record[INQUIRIES.ID]),
              question = record[INQUIRIES.QUESTION],
              askedAt = record[INQUIRIES.ASKED_AT].toInstant(),
              state =
                  when {
                    answer != null -> InquiryState.Answered(answer)
                    record[INQUIRIES.FAILED_AT] != null -> InquiryState.Failed
                    record[isInProgress] == true -> InquiryState.InProgress
                    else -> InquiryState.Waiting
                  },
              tryCount = record[INQUIRIES.TRY_COUNT],
          )
        }
  }

  fun listUnattended(dslContext: DSLContext): List<InquiryId> =
      dslContext
          .select(INQUIRIES.ID)
          .from(INQUIRIES)
          .where(isUnattended)
          .orderBy(INQUIRIES.ASKED_AT)
          .fetch { InquiryId(it.value1()) }

  /**
   * Leases the inquiry for a new try, if nobody is on it and it wasn't tried [maxTryCount] times.
   */
  fun lease(
      dslContext: DSLContext,
      inquiryId: InquiryId,
      leaseDuration: Duration,
      maxTryCount: Int,
  ): InquiryClaim? {
    val leaseId = UUID.randomUUID()
    return dslContext
        .update(INQUIRIES)
        .set(INQUIRIES.LEASE_ID, leaseId)
        .set(INQUIRIES.LEASE_UNTIL, leaseEnd(leaseDuration))
        .set(INQUIRIES.TRY_COUNT, INQUIRIES.TRY_COUNT.plus(1))
        .where(INQUIRIES.ID.eq(inquiryId.value), isUnattended, INQUIRIES.TRY_COUNT.lt(maxTryCount))
        .returning(INQUIRIES.QUESTION, INQUIRIES.TRY_COUNT)
        .fetchOne { InquiryClaim(inquiryId, leaseId, it.question, it.tryCount) }
  }

  /**
   * Fails the inquiry if nobody is on it, though it was tried [maxTryCount] times; whether it did.
   */
  fun failIfTriedOut(
      dslContext: DSLContext,
      inquiryId: InquiryId,
      maxTryCount: Int,
  ): Boolean =
      dslContext
          .update(INQUIRIES)
          .set(INQUIRIES.FAILED_AT, DSL.currentOffsetDateTime())
          .setNull(INQUIRIES.LEASE_ID)
          .setNull(INQUIRIES.LEASE_UNTIL)
          .where(
              INQUIRIES.ID.eq(inquiryId.value),
              isUnattended,
              INQUIRIES.TRY_COUNT.ge(maxTryCount),
          )
          .execute() == 1

  // What a claim's holder does. Each tells whether the claim still held, and does nothing if not

  fun renewLease(dslContext: DSLContext, claim: InquiryClaim, leaseDuration: Duration): Boolean =
      dslContext
          .update(INQUIRIES)
          .set(INQUIRIES.LEASE_UNTIL, leaseEnd(leaseDuration))
          .where(isHeldBy(claim))
          .execute() == 1

  /** Lets others lease the inquiry, leaving its [tryCount] as given. */
  fun release(dslContext: DSLContext, claim: InquiryClaim, tryCount: Int): Boolean =
      dslContext
          .update(INQUIRIES)
          .setNull(INQUIRIES.LEASE_ID)
          .setNull(INQUIRIES.LEASE_UNTIL)
          .set(INQUIRIES.TRY_COUNT, tryCount)
          .where(isHeldBy(claim))
          .execute() == 1

  /** Finishes the inquiry with [answer]. */
  fun answer(dslContext: DSLContext, claim: InquiryClaim, answer: String): Boolean =
      dslContext
          .update(INQUIRIES)
          .set(INQUIRIES.ANSWER, answer)
          .setNull(INQUIRIES.LEASE_ID)
          .setNull(INQUIRIES.LEASE_UNTIL)
          .where(isHeldBy(claim))
          .execute() == 1

  /** Finishes the inquiry without an answer. */
  fun fail(dslContext: DSLContext, claim: InquiryClaim): Boolean =
      dslContext
          .update(INQUIRIES)
          .set(INQUIRIES.FAILED_AT, DSL.currentOffsetDateTime())
          .setNull(INQUIRIES.LEASE_ID)
          .setNull(INQUIRIES.LEASE_UNTIL)
          .where(isHeldBy(claim))
          .execute() == 1
}
