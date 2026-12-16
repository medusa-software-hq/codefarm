package software.medusa.codefarm.backend.storage

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.jooq.impl.DSL
import software.medusa.codefarm.backend.core.AiReviewRoundId
import software.medusa.codefarm.backend.core.AttemptTrigger
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.HumanReviewId
import software.medusa.codefarm.backend.core.RepositoryId
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.TaskAttemptId
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.core.TaskRunId
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.storage.jooq.Tables.ATTEMPTS
import software.medusa.codefarm.backend.storage.jooq.Tables.REPOSITORIES
import software.medusa.codefarm.backend.storage.jooq.Tables.REVISION_COMMITS
import software.medusa.codefarm.backend.storage.jooq.Tables.TASKS

/** What a submitted attempt left: never changes. */
data class StoredRevision(
    val number: Int,
    val submittedAt: Instant,
    val summary: String,
    val ciPassed: Boolean,
    val commitByRepository: Map<RepositoryName, CommitHash>,
)

/** An attempt, as stored; its trigger turned into the sealed type SQL can't hold. */
data class StoredAttempt(
    val id: TaskAttemptId,
    val taskId: TaskId,
    val runId: TaskRunId,
    val trigger: AttemptTrigger,
    val startedAt: Instant,
    /** Null while it's pending. */
    val revision: StoredRevision?,
)

/** Tasks' attempts and the revisions they leave. */
class AttemptStore {
  /** Starts an attempt of the task, owning the run [runId], as [trigger] asks. */
  fun insertAttempt(
      tx: Transaction,
      task: TaskId,
      runId: TaskRunId,
      trigger: AttemptTrigger,
  ): TaskAttemptId {
    val id = TaskAttemptId(newUuid())
    tx.dsl
        .insertInto(ATTEMPTS)
        .set(ATTEMPTS.ID, id.value)
        .set(ATTEMPTS.TASK_ID, task.value)
        .set(ATTEMPTS.RUN_ID, runId.value)
        .set(
            ATTEMPTS.TRIGGERED_BY_AI_REVIEW_ROUND_ID,
            (trigger as? AttemptTrigger.AiReviewTrigger)?.roundId?.value,
        )
        .set(
            ATTEMPTS.TRIGGERED_BY_HUMAN_REVIEW_ID,
            (trigger as? AttemptTrigger.HumanReviewTrigger)?.reviewId?.value,
        )
        .execute()
    return id
  }

  /** The attempt that owns the run, if one does. */
  fun findAttemptOfRun(tx: ReadTransaction, id: TaskRunId): TaskAttemptId? =
      tx.dsl
          .select(ATTEMPTS.ID)
          .from(ATTEMPTS)
          .where(ATTEMPTS.RUN_ID.eq(id.value))
          .fetchOne()
          ?.value1()
          ?.let(::TaskAttemptId)

  /** The cycle of the attempt's task; null if the attempt is gone. */
  fun findCycleOfAttempt(tx: ReadTransaction, id: TaskAttemptId): CycleId? =
      tx.dsl
          .select(TASKS.CYCLE_ID)
          .from(ATTEMPTS)
          .join(TASKS)
          .on(TASKS.ID.eq(ATTEMPTS.TASK_ID))
          .where(ATTEMPTS.ID.eq(id.value))
          .fetchOne()
          ?.value1()
          ?.let(::CycleId)

  /**
   * Ends a pending attempt with its revision, numbered after the task's last; the caller holds the
   * cycle's lock.
   */
  fun markSubmitted(
      tx: Transaction,
      id: TaskAttemptId,
      summary: String,
      ciPassed: Boolean,
      commits: Map<RepositoryId, CommitHash>,
  ) {
    val task =
        tx.dsl
            .select(ATTEMPTS.TASK_ID)
            .from(ATTEMPTS)
            .where(ATTEMPTS.ID.eq(id.value))
            .fetchSingle()
            .value1()
    val last =
        tx.dsl
            .select(DSL.max(ATTEMPTS.REVISION_NUMBER))
            .from(ATTEMPTS)
            .where(ATTEMPTS.TASK_ID.eq(task))
            .fetchOne()
            ?.value1() ?: 0
    tx.dsl
        .update(ATTEMPTS)
        .set(ATTEMPTS.SUBMITTED_AT, OffsetDateTime.now(ZoneOffset.UTC))
        .set(ATTEMPTS.REVISION_NUMBER, last + 1)
        .set(ATTEMPTS.SUMMARY, summary)
        .set(ATTEMPTS.CI_PASSED, ciPassed)
        .where(ATTEMPTS.ID.eq(id.value), ATTEMPTS.SUBMITTED_AT.isNull)
        .execute()
    commits.forEach { (repository, commit) ->
      tx.dsl
          .insertInto(REVISION_COMMITS)
          .set(REVISION_COMMITS.ATTEMPT_ID, id.value)
          .set(REVISION_COMMITS.REPOSITORY_ID, repository.value)
          .set(REVISION_COMMITS.COMMIT, commit.value)
          .execute()
    }
  }

  /** The attempts of the cycle's tasks. */
  fun listAttempts(tx: ReadTransaction, id: CycleId): List<StoredAttempt> {
    val commits =
        tx.dsl
            .select(REVISION_COMMITS.ATTEMPT_ID, REPOSITORIES.NAME, REVISION_COMMITS.COMMIT)
            .from(REVISION_COMMITS)
            .join(REPOSITORIES)
            .on(REPOSITORIES.ID.eq(REVISION_COMMITS.REPOSITORY_ID))
            .join(ATTEMPTS)
            .on(ATTEMPTS.ID.eq(REVISION_COMMITS.ATTEMPT_ID))
            .join(TASKS)
            .on(TASKS.ID.eq(ATTEMPTS.TASK_ID))
            .where(TASKS.CYCLE_ID.eq(id.value))
            .fetch()
            .groupBy({ it.value1() }, { RepositoryName(it.value2()) to CommitHash(it.value3()) })

    return tx.dsl
        .select(ATTEMPTS.asterisk())
        .from(ATTEMPTS)
        .join(TASKS)
        .on(TASKS.ID.eq(ATTEMPTS.TASK_ID))
        .where(TASKS.CYCLE_ID.eq(id.value))
        .orderBy(ATTEMPTS.STARTED_AT, ATTEMPTS.ID)
        .fetch { record ->
          val attempt = record.into(ATTEMPTS)
          StoredAttempt(
              id = TaskAttemptId(attempt.id),
              taskId = TaskId(attempt.taskId),
              runId = TaskRunId(attempt.runId),
              trigger =
                  attempt.triggeredByAiReviewRoundId?.let {
                    AttemptTrigger.AiReviewTrigger(AiReviewRoundId(it))
                  }
                      ?: attempt.triggeredByHumanReviewId?.let {
                        AttemptTrigger.HumanReviewTrigger(HumanReviewId(it))
                      }
                      ?: AttemptTrigger.InitialAttempt,
              startedAt = attempt.startedAt.toInstant(),
              revision =
                  attempt.submittedAt?.let { submittedAt ->
                    StoredRevision(
                        number = attempt.revisionNumber,
                        submittedAt = submittedAt.toInstant(),
                        summary = attempt.summary,
                        ciPassed = attempt.ciPassed,
                        commitByRepository = commits[attempt.id].orEmpty().toMap(),
                    )
                  },
          )
        }
  }
}
