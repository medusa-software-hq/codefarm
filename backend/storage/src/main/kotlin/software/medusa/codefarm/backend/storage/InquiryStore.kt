package software.medusa.codefarm.backend.storage

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import org.jooq.impl.DSL
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.InquiryId
import software.medusa.codefarm.backend.core.TaskAttemptId
import software.medusa.codefarm.backend.core.TaskRunId
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.storage.jooq.Tables.ATTEMPTS
import software.medusa.codefarm.backend.storage.jooq.Tables.INQUIRIES
import software.medusa.codefarm.backend.storage.jooq.Tables.TASKS

/** A person's question about an attempt under review; its answer is null while it's open. */
data class StoredInquiry(
    val id: InquiryId,
    val subjectAttemptId: TaskAttemptId,
    val position: Int,
    val question: String,
    val runId: TaskRunId,
    val askedAt: Instant,
    val answer: String?,
)

/** Inquiries: questions asked during human review, answered by the implementer. */
class InquiryStore {
  /** Asks a question about the attempt, after the ones before; the run [runId] answers it. */
  fun insertInquiry(
      tx: Transaction,
      subject: TaskAttemptId,
      question: String,
      runId: TaskRunId,
  ): InquiryId {
    val id = InquiryId(newUuid())
    val last =
        tx.dsl
            .select(DSL.max(INQUIRIES.POSITION))
            .from(INQUIRIES)
            .where(INQUIRIES.SUBJECT_ATTEMPT_ID.eq(subject.value))
            .fetchOne()
            ?.value1() ?: 0
    tx.dsl
        .insertInto(INQUIRIES)
        .set(INQUIRIES.ID, id.value)
        .set(INQUIRIES.SUBJECT_ATTEMPT_ID, subject.value)
        .set(INQUIRIES.POSITION, last + 1)
        .set(INQUIRIES.QUESTION, question)
        .set(INQUIRIES.RUN_ID, runId.value)
        .execute()
    return id
  }

  /** Copies the answer onto the inquiry, once. */
  fun answerInquiry(tx: Transaction, id: InquiryId, answer: String) {
    tx.dsl
        .update(INQUIRIES)
        .set(INQUIRIES.ANSWER, answer)
        .set(INQUIRIES.ANSWERED_AT, OffsetDateTime.now(ZoneOffset.UTC))
        .where(INQUIRIES.ID.eq(id.value), INQUIRIES.ANSWER.isNull)
        .execute()
  }

  /** The attempt the inquiry that owns the run asks about, if an inquiry owns it. */
  fun findSubjectOfRun(tx: ReadTransaction, id: UUID): TaskAttemptId? =
      tx.dsl
          .select(INQUIRIES.SUBJECT_ATTEMPT_ID)
          .from(INQUIRIES)
          .where(INQUIRIES.RUN_ID.eq(id))
          .fetchOne()
          ?.value1()
          ?.let(::TaskAttemptId)

  /** The cycle of the inquiry's task; null if it's gone. */
  fun findCycleOfInquiry(tx: ReadTransaction, id: InquiryId): CycleId? =
      tx.dsl
          .select(TASKS.CYCLE_ID)
          .from(INQUIRIES)
          .join(ATTEMPTS)
          .on(ATTEMPTS.ID.eq(INQUIRIES.SUBJECT_ATTEMPT_ID))
          .join(TASKS)
          .on(TASKS.ID.eq(ATTEMPTS.TASK_ID))
          .where(INQUIRIES.ID.eq(id.value))
          .fetchOne()
          ?.value1()
          ?.let(::CycleId)

  /** The inquiries about the cycle's attempts, in order. */
  fun listInquiries(tx: ReadTransaction, id: CycleId): List<StoredInquiry> =
      tx.dsl
          .select(INQUIRIES.asterisk())
          .from(INQUIRIES)
          .join(ATTEMPTS)
          .on(ATTEMPTS.ID.eq(INQUIRIES.SUBJECT_ATTEMPT_ID))
          .join(TASKS)
          .on(TASKS.ID.eq(ATTEMPTS.TASK_ID))
          .where(TASKS.CYCLE_ID.eq(id.value))
          .orderBy(INQUIRIES.SUBJECT_ATTEMPT_ID, INQUIRIES.POSITION)
          .fetch { record ->
            val inquiry = record.into(INQUIRIES)
            StoredInquiry(
                InquiryId(inquiry.id),
                TaskAttemptId(inquiry.subjectAttemptId),
                inquiry.position,
                inquiry.question,
                TaskRunId(inquiry.runId),
                inquiry.askedAt.toInstant(),
                inquiry.answer,
            )
          }
}
