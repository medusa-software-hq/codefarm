package software.medusa.codefarm.backend.domain_logic

import software.medusa.codefarm.backend.channel.JobBell
import software.medusa.codefarm.backend.core.AiReviewRoundId
import software.medusa.codefarm.backend.core.AiReviewRunId
import software.medusa.codefarm.backend.core.AttemptTrigger
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.InquiryId
import software.medusa.codefarm.backend.core.TaskAttemptId
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.core.TaskRunId
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.storage.AttemptStore
import software.medusa.codefarm.backend.storage.InquiryStore
import software.medusa.codefarm.backend.storage.JobStore
import software.medusa.codefarm.backend.storage.ReviewStore
import software.medusa.codefarm.backend.storage.RunStore
import software.medusa.codefarm.backend.storage.StoredAttempt
import software.medusa.codefarm.backend.storage.StoredTask
import software.medusa.codefarm.backend.storage.TaskStore
import software.medusa.codefarm.backend.storage.Transaction

/**
 * Steps that move tasks forward, shared by several services. They take a transaction and never open
 * one; the caller holds the cycle's row lock, so two steps can't each miss the other.
 */
internal class TaskChain(
    private val tasks: TaskStore,
    private val attempts: AttemptStore,
    private val runs: RunStore,
    private val reviews: ReviewStore,
    private val inquiries: InquiryStore,
    private val jobs: JobStore,
    private val bell: JobBell,
) {
  /** Starts the initial attempt of every task that is ready. */
  fun startReadyTasks(tx: Transaction, id: CycleId) {
    readyTasks(tasks.listTasks(tx, id), attempts.listAttempts(tx, id)).forEach {
      startAttempt(tx, it, AttemptTrigger.InitialAttempt)
    }
  }

  /** Starts an attempt of the task, and the job that runs it. */
  fun startAttempt(tx: Transaction, id: TaskId, trigger: AttemptTrigger): TaskAttemptId {
    val runId = TaskRunId(runs.insertRun(tx))
    val attemptId = attempts.insertAttempt(tx, id, runId, trigger)
    enqueue(tx, WorkJob.AttemptJob(attemptId))
    return attemptId
  }

  /** Starts the AI's review of a submitted attempt, and the job that runs it. */
  fun startAiReview(tx: Transaction, subject: TaskAttemptId): AiReviewRoundId {
    val runId = AiReviewRunId(runs.insertRun(tx))
    val roundId = reviews.insertAiReviewRound(tx, subject, runId)
    enqueue(tx, WorkJob.AiReviewJob(roundId))
    return roundId
  }

  /** Asks the implementer a question about a submitted attempt, and starts the job answering it. */
  fun startInquiry(tx: Transaction, subject: TaskAttemptId, question: String): InquiryId {
    val runId = TaskRunId(runs.insertRun(tx))
    val id = inquiries.insertInquiry(tx, subject, question, runId)
    enqueue(tx, WorkJob.InquiryJob(id))
    return id
  }

  /** Starts taking the task's pull requests out of draft. */
  fun startPublication(tx: Transaction, task: TaskId) {
    enqueue(tx, WorkJob.PublishJob(task))
  }

  /** Adds a job in the transaction of the fact that needs it, and wakes the worker after it. */
  private fun enqueue(tx: Transaction, job: WorkJob) {
    jobs.enqueue(tx, job)
    tx.afterCommit { bell.ring() }
  }
}

/** The tasks that never had an attempt and whose dependencies are all published. */
internal fun readyTasks(tasks: List<StoredTask>, attempts: List<StoredAttempt>): List<TaskId> {
  val started = attempts.map { it.taskId }.toSet()
  val published = tasks.filter { it.isPublished }.map { it.id }.toSet()
  return tasks.filter { it.id !in started && published.containsAll(it.dependsOn) }.map { it.id }
}
