package software.medusa.codefarm.backend.storage

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import software.medusa.codefarm.backend.core.AiReviewRoundId
import software.medusa.codefarm.backend.core.AiReviewRunId
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.Feedback
import software.medusa.codefarm.backend.core.HumanReviewId
import software.medusa.codefarm.backend.core.TaskAttemptId
import software.medusa.codefarm.backend.core.Verdict
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.storage.jooq.Tables.AI_REVIEW_ROUNDS
import software.medusa.codefarm.backend.storage.jooq.Tables.ATTEMPTS
import software.medusa.codefarm.backend.storage.jooq.Tables.HUMAN_REVIEWS
import software.medusa.codefarm.backend.storage.jooq.Tables.TASKS

/** An AI review round, as stored; its verdict is null while it runs. */
data class StoredAiReviewRound(
    val id: AiReviewRoundId,
    val subjectAttemptId: TaskAttemptId,
    val runId: AiReviewRunId,
    val startedAt: Instant,
    val verdict: Verdict?,
)

/** A person's review of an attempt, written when they decided. */
data class StoredHumanReview(
    val id: HumanReviewId,
    val subjectAttemptId: TaskAttemptId,
    val verdict: Verdict,
    val decidedAt: Instant,
)

/** Reviews of submitted attempts: the AI's rounds and the person's. */
class ReviewStore {
  /** Starts the AI's review of a submitted attempt, owning the run [runId]. */
  fun insertAiReviewRound(
      tx: Transaction,
      subject: TaskAttemptId,
      runId: AiReviewRunId,
  ): AiReviewRoundId {
    val id = AiReviewRoundId(newUuid())
    tx.dsl
        .insertInto(AI_REVIEW_ROUNDS)
        .set(AI_REVIEW_ROUNDS.ID, id.value)
        .set(AI_REVIEW_ROUNDS.SUBJECT_ATTEMPT_ID, subject.value)
        .set(AI_REVIEW_ROUNDS.RUN_ID, runId.value)
        .execute()
    return id
  }

  /** Records the round's verdict, once. */
  fun decideAiReviewRound(tx: Transaction, id: AiReviewRoundId, verdict: Verdict) {
    tx.dsl
        .update(AI_REVIEW_ROUNDS)
        .set(AI_REVIEW_ROUNDS.VERDICT, verdict.toColumn())
        .set(AI_REVIEW_ROUNDS.FEEDBACK, (verdict as? Verdict.ChangesRequested)?.feedback?.text)
        .set(AI_REVIEW_ROUNDS.DECIDED_AT, OffsetDateTime.now(ZoneOffset.UTC))
        .where(AI_REVIEW_ROUNDS.ID.eq(id.value), AI_REVIEW_ROUNDS.VERDICT.isNull)
        .execute()
  }

  /** Records the person's review of the attempt. */
  fun insertHumanReview(tx: Transaction, subject: TaskAttemptId, verdict: Verdict): HumanReviewId {
    val id = HumanReviewId(newUuid())
    tx.dsl
        .insertInto(HUMAN_REVIEWS)
        .set(HUMAN_REVIEWS.ID, id.value)
        .set(HUMAN_REVIEWS.SUBJECT_ATTEMPT_ID, subject.value)
        .set(HUMAN_REVIEWS.VERDICT, verdict.toColumn())
        .set(HUMAN_REVIEWS.FEEDBACK, (verdict as? Verdict.ChangesRequested)?.feedback?.text)
        .execute()
    return id
  }

  /** The person's reviews of the cycle's tasks, oldest first. */
  fun listHumanReviews(tx: ReadTransaction, id: CycleId): List<StoredHumanReview> =
      tx.dsl
          .select(HUMAN_REVIEWS.asterisk())
          .from(HUMAN_REVIEWS)
          .join(ATTEMPTS)
          .on(ATTEMPTS.ID.eq(HUMAN_REVIEWS.SUBJECT_ATTEMPT_ID))
          .join(TASKS)
          .on(TASKS.ID.eq(ATTEMPTS.TASK_ID))
          .where(TASKS.CYCLE_ID.eq(id.value))
          .orderBy(HUMAN_REVIEWS.DECIDED_AT, HUMAN_REVIEWS.ID)
          .fetch { record ->
            val review = record.into(HUMAN_REVIEWS)
            StoredHumanReview(
                HumanReviewId(review.id),
                TaskAttemptId(review.subjectAttemptId),
                verdictOf(review.verdict, review.feedback),
                review.decidedAt.toInstant(),
            )
          }

  /** The attempt the round that owns the run reviews, if a round owns it. */
  fun findSubjectOfRun(tx: ReadTransaction, id: java.util.UUID): TaskAttemptId? =
      tx.dsl
          .select(AI_REVIEW_ROUNDS.SUBJECT_ATTEMPT_ID)
          .from(AI_REVIEW_ROUNDS)
          .where(AI_REVIEW_ROUNDS.RUN_ID.eq(id))
          .fetchOne()
          ?.value1()
          ?.let(::TaskAttemptId)

  /** The cycle of the round's task; null if the round is gone. */
  fun findCycleOfAiReviewRound(tx: ReadTransaction, id: AiReviewRoundId): CycleId? =
      tx.dsl
          .select(TASKS.CYCLE_ID)
          .from(AI_REVIEW_ROUNDS)
          .join(ATTEMPTS)
          .on(ATTEMPTS.ID.eq(AI_REVIEW_ROUNDS.SUBJECT_ATTEMPT_ID))
          .join(TASKS)
          .on(TASKS.ID.eq(ATTEMPTS.TASK_ID))
          .where(AI_REVIEW_ROUNDS.ID.eq(id.value))
          .fetchOne()
          ?.value1()
          ?.let(::CycleId)

  /** The AI review rounds of the cycle's tasks, oldest first. */
  fun listAiReviewRounds(tx: ReadTransaction, id: CycleId): List<StoredAiReviewRound> =
      tx.dsl
          .select(AI_REVIEW_ROUNDS.asterisk())
          .from(AI_REVIEW_ROUNDS)
          .join(ATTEMPTS)
          .on(ATTEMPTS.ID.eq(AI_REVIEW_ROUNDS.SUBJECT_ATTEMPT_ID))
          .join(TASKS)
          .on(TASKS.ID.eq(ATTEMPTS.TASK_ID))
          .where(TASKS.CYCLE_ID.eq(id.value))
          .orderBy(AI_REVIEW_ROUNDS.STARTED_AT, AI_REVIEW_ROUNDS.ID)
          .fetch { record ->
            val round = record.into(AI_REVIEW_ROUNDS)
            StoredAiReviewRound(
                id = AiReviewRoundId(round.id),
                subjectAttemptId = TaskAttemptId(round.subjectAttemptId),
                runId = AiReviewRunId(round.runId),
                startedAt = round.startedAt.toInstant(),
                verdict = round.verdict?.let { verdictOf(it, round.feedback) },
            )
          }
}

internal fun Verdict.toColumn() =
    when (this) {
      Verdict.Approved -> "approved"
      is Verdict.ChangesRequested -> "changes_requested"
    }

internal fun verdictOf(column: String, feedback: String?): Verdict =
    when (column) {
      "approved" -> Verdict.Approved
      "changes_requested" -> Verdict.ChangesRequested(Feedback(checkNotNull(feedback)))
      else -> error("Unknown verdict $column")
    }
