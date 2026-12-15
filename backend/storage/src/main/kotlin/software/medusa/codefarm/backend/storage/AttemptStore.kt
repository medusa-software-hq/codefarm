package software.medusa.codefarm.backend.storage

import java.time.Instant
import software.medusa.codefarm.backend.core.AiReviewRoundId
import software.medusa.codefarm.backend.core.AttemptTrigger
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.HumanReviewId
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
