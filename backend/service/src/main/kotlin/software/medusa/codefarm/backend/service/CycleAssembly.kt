package software.medusa.codefarm.backend.service

import software.medusa.codefarm.backend.core.AttemptTrigger
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.Verdict
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.storage.StoredAiReviewRound
import software.medusa.codefarm.backend.storage.StoredAttempt
import software.medusa.codefarm.backend.storage.StoredCycle
import software.medusa.codefarm.backend.storage.StoredRevision
import software.medusa.codefarm.backend.storage.StoredTask

// Pure functions that turn the stores' flat lists into what the API returns, testable without a
// database

/** A cycle's records, as the stores list them. */
internal data class CycleRecords(
    val tasks: List<StoredTask>,
    val attempts: List<StoredAttempt> = emptyList(),
    val aiReviewRounds: List<StoredAiReviewRound> = emptyList(),
    val stuckJobs: Set<WorkJob> = emptySet(),
) {
  private val attemptsByTask = attempts.groupBy { it.taskId }
  private val roundBySubject = aiReviewRounds.associateBy { it.subjectAttemptId }

  fun records(task: StoredTask) =
      TaskRecords(
          task,
          attemptsByTask[task.id].orEmpty(),
          attemptsByTask[task.id].orEmpty().mapNotNull { roundBySubject[it.id] },
          stuckJobs,
      )
}

/** One task's records: its attempts, oldest first, and the AI's rounds on them. */
internal data class TaskRecords(
    val task: StoredTask,
    val attempts: List<StoredAttempt>,
    val aiReviewRounds: List<StoredAiReviewRound>,
    val stuckJobs: Set<WorkJob>,
) {
  fun roundOf(attempt: StoredAttempt) = aiReviewRounds.firstOrNull {
    it.subjectAttemptId == attempt.id
  }

  fun followUpOf(round: StoredAiReviewRound) = attempts.firstOrNull {
    (it.trigger as? AttemptTrigger.AiReviewTrigger)?.roundId == round.id
  }
}

/** The stage a person sees a task at, from its records. */
internal fun stageOf(records: TaskRecords, cycle: CycleState): TaskStage {
  val latest = records.attempts.lastOrNull()
  return when {
    records.task.isPublished -> TaskStage.Published
    latest == null -> if (cycle == CycleState.Running) TaskStage.Waiting else TaskStage.Draft
    latest.revision == null -> TaskStage.Work
    else ->
        when (records.roundOf(latest)?.verdict) {
          null -> if (records.roundOf(latest) == null) TaskStage.HumanReview else TaskStage.AiReview
          Verdict.Approved -> TaskStage.HumanReview
          // Its follow-up attempt starts in the same transaction
          is Verdict.ChangesRequested -> TaskStage.Work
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
  val rounds = mutableListOf<AiReviewRoundDump>()
  var subject: StoredAttempt? = initial
  var approved: StoredRevision? = null
  while (subject?.revision != null) {
    val revision = subject.revision!!
    val round = records.roundOf(subject) ?: break
    val followUp = records.followUpOf(round)
    rounds +=
        AiReviewRoundDump(
            reviewedRevision = revision.toRevision(),
            runId = round.runId,
            state =
                when (val verdict = round.verdict) {
                  null -> AiReviewRunningState(WorkJob.AiReviewJob(round.id) in records.stuckJobs)
                  Verdict.Approved -> ReviewApprovedState.also { approved = revision }
                  is Verdict.ChangesRequested ->
                      ReviewRequestedChangesState(
                          verdict.feedback.text,
                          assembleAttemptDump(checkNotNull(followUp), records.stuckJobs),
                      )
                },
        )
    subject = followUp
  }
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
      aiReviewDump = rounds.takeIf { it.isNotEmpty() }?.let(::AiReviewDump),
      // The person's reviews and inquiries come with the step that runs them
      humanReviewDump =
          approved?.let {
            HumanReviewDump(
                listOf(HumanReviewRoundDump(it.toRevision(), emptyList(), HumanReviewInReviewState))
            )
          },
      publicationDump = null,
  )
}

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
