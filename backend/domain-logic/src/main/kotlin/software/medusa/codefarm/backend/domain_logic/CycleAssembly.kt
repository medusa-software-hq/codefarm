package software.medusa.codefarm.backend.domain_logic

import software.medusa.codefarm.backend.core.AttemptTrigger
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.Verdict
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.storage.StoredAiReviewRound
import software.medusa.codefarm.backend.storage.StoredAttempt
import software.medusa.codefarm.backend.storage.StoredCycle
import software.medusa.codefarm.backend.storage.StoredHumanReview
import software.medusa.codefarm.backend.storage.StoredInquiry
import software.medusa.codefarm.backend.storage.StoredRevision
import software.medusa.codefarm.backend.storage.StoredTask

// Pure functions that turn the stores' flat lists into what the API returns, testable without a
// database

/** A cycle's records, as the stores list them. */
internal data class CycleRecords(
    val tasks: List<StoredTask>,
    val attempts: List<StoredAttempt> = emptyList(),
    val aiReviewRounds: List<StoredAiReviewRound> = emptyList(),
    val humanReviews: List<StoredHumanReview> = emptyList(),
    val inquiries: List<StoredInquiry> = emptyList(),
    val stuckJobs: Set<WorkJob> = emptySet(),
) {
  private val attemptsByTask = attempts.groupBy { it.taskId }
  private val roundBySubject = aiReviewRounds.associateBy { it.subjectAttemptId }
  private val reviewBySubject = humanReviews.associateBy { it.subjectAttemptId }
  private val inquiriesBySubject = inquiries.groupBy { it.subjectAttemptId }

  fun records(task: StoredTask): TaskRecords {
    val taskAttempts = attemptsByTask[task.id].orEmpty()
    return TaskRecords(
        task,
        taskAttempts,
        taskAttempts.mapNotNull { roundBySubject[it.id] },
        stuckJobs,
        taskAttempts.mapNotNull { reviewBySubject[it.id] },
        taskAttempts.flatMap { inquiriesBySubject[it.id].orEmpty() },
    )
  }
}

/** One task's records: its attempts, oldest first, and the AI's rounds on them. */
internal data class TaskRecords(
    val task: StoredTask,
    val attempts: List<StoredAttempt>,
    val aiReviewRounds: List<StoredAiReviewRound>,
    val stuckJobs: Set<WorkJob>,
    val humanReviews: List<StoredHumanReview> = emptyList(),
    val inquiries: List<StoredInquiry> = emptyList(),
) {
  fun roundOf(attempt: StoredAttempt) = aiReviewRounds.firstOrNull {
    it.subjectAttemptId == attempt.id
  }

  fun humanReviewOf(attempt: StoredAttempt) = humanReviews.firstOrNull {
    it.subjectAttemptId == attempt.id
  }

  fun inquiriesOf(attempt: StoredAttempt) = inquiries.filter { it.subjectAttemptId == attempt.id }

  fun followUpOf(round: StoredAiReviewRound) = attempts.firstOrNull {
    (it.trigger as? AttemptTrigger.AiReviewTrigger)?.roundId == round.id
  }

  fun followUpOf(review: StoredHumanReview) = attempts.firstOrNull {
    (it.trigger as? AttemptTrigger.HumanReviewTrigger)?.reviewId == review.id
  }
}

/** The stage a person sees a task at, from its records. */
internal fun stageOf(records: TaskRecords, cycle: CycleState): TaskStage {
  val latest = records.attempts.lastOrNull()
  return when {
    records.task.isPublished -> TaskStage.Published
    latest == null -> if (cycle == CycleState.Running) TaskStage.Waiting else TaskStage.Draft
    latest.revision == null -> TaskStage.Work
    else -> stageAfterSubmission(records, latest)
  }
}

private fun stageAfterSubmission(records: TaskRecords, latest: StoredAttempt): TaskStage {
  val round = records.roundOf(latest)
  return when (records.humanReviewOf(latest)?.verdict) {
    Verdict.Approved -> TaskStage.Publication
    // Each change request starts its follow-up in the same transaction
    is Verdict.ChangesRequested -> TaskStage.Work
    null ->
        when {
          round == null -> TaskStage.HumanReview
          round.verdict == null -> TaskStage.AiReview
          round.verdict == Verdict.Approved -> TaskStage.HumanReview
          else -> TaskStage.Work
        }
  }
}

internal fun StoredTask.toDefinition() =
    TaskDefinition(
        title = title,
        spec = spec,
        branch = branch,
        repositories = repositories.map { it.name },
        dependencies = dependsOn,
    )

/** One cycle whole, from its records. */
internal fun assembleCycleDump(cycle: StoredCycle, records: CycleRecords): CycleDump =
    CycleDump(
        id = cycle.id,
        index = CycleIndex(cycle.position),
        state = cycle.state,
        taskDumpById =
            records.tasks.associate { task ->
              val taskRecords = records.records(task)
              task.id to
                  TaskDump(
                      id = task.id,
                      definition = task.toDefinition(),
                      stage = stageOf(taskRecords, cycle.state),
                      executionDump = assembleExecutionDump(taskRecords),
                  )
            },
    )

/** What a started task did so far; null while it's pending. */
internal fun assembleExecutionDump(records: TaskRecords): TaskExecutionDump? {
  val initial =
      records.attempts.firstOrNull { it.trigger == AttemptTrigger.InitialAttempt } ?: return null
  val (aiRounds, approved) = assembleAiRounds(records, initial)
  val humanRounds = approved?.let { assembleHumanRounds(records, it) }.orEmpty()
  val publishing = (humanRounds.lastOrNull()?.state == ReviewApprovedState)
  return TaskExecutionDump(
      pullRequestDumpByRepository =
          records.task.repositories
              .mapNotNull { repository ->
                repository.pullRequest?.let {
                  repository.name to PullRequestDump(it.number, it.title, it.description)
                }
              }
              .toMap(),
      initialAttemptDump = assembleAttemptDump(initial, records.stuckJobs),
      aiReviewDump = aiRounds.takeIf { it.isNotEmpty() }?.let(::AiReviewDump),
      humanReviewDump = humanRounds.takeIf { it.isNotEmpty() }?.let(::HumanReviewDump),
      publicationDump = if (publishing) assemblePublication(records) else null,
  )
}

/** The AI's rounds from [initial] on, and the attempt it approved, if it did. */
private fun assembleAiRounds(
    records: TaskRecords,
    initial: StoredAttempt,
): Pair<List<AiReviewRoundDump>, StoredAttempt?> {
  val rounds = mutableListOf<AiReviewRoundDump>()
  var subject: StoredAttempt? = initial
  while (subject?.revision != null) {
    val revision = subject.revision!!
    val round = records.roundOf(subject) ?: break
    val followUp = records.followUpOf(round)
    val verdict = round.verdict
    rounds +=
        AiReviewRoundDump(
            reviewedRevision = revision.toRevision(),
            runId = round.runId,
            state =
                when (verdict) {
                  null -> AiReviewRunningState(WorkJob.AiReviewJob(round.id) in records.stuckJobs)
                  Verdict.Approved -> ReviewApprovedState
                  is Verdict.ChangesRequested ->
                      ReviewRequestedChangesState(
                          verdict.feedback.text,
                          assembleAttemptDump(checkNotNull(followUp), records.stuckJobs),
                      )
                },
        )
    if (verdict == Verdict.Approved) return rounds to subject
    subject = followUp
  }
  return rounds to null
}

/** The person's rounds from the attempt the AI approved on. */
private fun assembleHumanRounds(
    records: TaskRecords,
    approved: StoredAttempt,
): List<HumanReviewRoundDump> {
  val rounds = mutableListOf<HumanReviewRoundDump>()
  var subject: StoredAttempt? = approved
  while (subject?.revision != null) {
    val review = records.humanReviewOf(subject)
    val followUp = review?.let { records.followUpOf(it) }
    rounds +=
        HumanReviewRoundDump(
            reviewedRevision = subject.revision!!.toRevision(),
            inquiryDumps =
                records.inquiriesOf(subject).map {
                  InquiryDump(
                      questionMessage = it.question,
                      runId = it.runId,
                      state =
                          it.answer?.let(::InquiryAnsweredState)
                              ?: InquiryRunningState(
                                  WorkJob.InquiryJob(it.id) in records.stuckJobs
                              ),
                  )
                },
            state =
                when (val verdict = review?.verdict) {
                  null -> HumanReviewInReviewState
                  Verdict.Approved -> ReviewApprovedState
                  is Verdict.ChangesRequested ->
                      ReviewRequestedChangesState(
                          verdict.feedback.text,
                          assembleAttemptDump(checkNotNull(followUp), records.stuckJobs),
                      )
                },
        )
    subject = followUp
  }
  return rounds
}

private fun assemblePublication(records: TaskRecords) =
    PublicationDump(
        if (records.task.isPublished) {
          PublicationFinishedState(
              records.task.repositories.mapNotNull { it.pullRequest?.publishedAt }.max()
          )
        } else {
          PublicationInProgressState(WorkJob.PublishJob(records.task.id) in records.stuckJobs)
        }
    )

internal fun StoredRevision.toRevision() =
    Revision(
        number = number,
        submittedAt = submittedAt,
        summary = summary,
        ciPassed = ciPassed,
        commitByRepository = commitByRepository,
    )

internal fun assembleAttemptDump(attempt: StoredAttempt, stuckJobs: Set<WorkJob>) =
    TaskAttemptDump(
        id = attempt.id,
        runId = attempt.runId,
        startedAt = attempt.startedAt,
        state =
            when (val revision = attempt.revision) {
              null -> TaskAttemptInProgressState(WorkJob.AttemptJob(attempt.id) in stuckJobs)
              else -> TaskAttemptFinishedState(revision.toRevision())
            },
    )

/** A cycle with a few counts, from its records. */
internal fun summarizeCycle(cycle: StoredCycle, records: CycleRecords): CycleSummary {
  val stages = records.tasks.map { stageOf(records.records(it), cycle.state) }
  return CycleSummary(
      id = cycle.id,
      index = CycleIndex(cycle.position),
      state = cycle.state,
      progressSummary =
          CycleProgressSummary(
              taskCount = records.tasks.size,
              inHumanReviewCount = stages.count { it == TaskStage.HumanReview },
              publishedCount = stages.count { it == TaskStage.Published },
          ),
  )
}
