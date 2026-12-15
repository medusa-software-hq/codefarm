package software.medusa.codefarm.backend.service

import software.medusa.codefarm.backend.core.AttemptTrigger
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.storage.StoredAttempt
import software.medusa.codefarm.backend.storage.StoredCycle
import software.medusa.codefarm.backend.storage.StoredTask

// Pure functions that turn the stores' flat lists into what the API returns, testable without a
// database

/** The stage a person sees a task at, from its records. */
internal fun stageOf(
    task: StoredTask,
    cycle: CycleState,
    attempts: List<StoredAttempt>,
): TaskStage =
    when {
      task.isPublished -> TaskStage.Published
      attempts.isEmpty() -> if (cycle == CycleState.Running) TaskStage.Waiting else TaskStage.Draft
      // Reviews and publication come with the steps that run them
      else -> TaskStage.Work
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
internal fun assembleCycleDump(
    cycle: StoredCycle,
    tasks: List<StoredTask>,
    attempts: List<StoredAttempt>,
    stuckJobs: List<WorkJob> = emptyList(),
): CycleDump {
  val attemptsByTask = attempts.groupBy { it.taskId }
  val stuck = stuckJobs.toSet()
  return CycleDump(
      id = cycle.id,
      index = CycleIndex(cycle.position),
      state = cycle.state,
      taskDumpById =
          tasks.associate { task ->
            task.id to
                TaskDump(
                    id = task.id,
                    definition = task.toDefinition(),
                    stage = stageOf(task, cycle.state, attemptsByTask[task.id].orEmpty()),
                    executionDump =
                        assembleExecutionDump(task, attemptsByTask[task.id].orEmpty(), stuck),
                )
          },
  )
}

/** What a started task did so far; null while it's pending. */
internal fun assembleExecutionDump(
    task: StoredTask,
    attempts: List<StoredAttempt>,
    stuckJobs: Set<WorkJob>,
): TaskExecutionDump? {
  val initial = attempts.firstOrNull { it.trigger == AttemptTrigger.InitialAttempt } ?: return null
  return TaskExecutionDump(
      pullRequestDumpByRepository =
          task.repositories
              .mapNotNull { repository ->
                repository.pullRequest?.let {
                  repository.name to PullRequestDump(it.number, it.title, it.description)
                }
              }
              .toMap(),
      initialAttemptDump = assembleAttemptDump(initial, stuckJobs),
      // Reviews and publication come with the steps that run them
      aiReviewDump = null,
      humanReviewDump = null,
      publicationDump = null,
  )
}

internal fun assembleAttemptDump(attempt: StoredAttempt, stuckJobs: Set<WorkJob>) =
    TaskAttemptDump(
        id = attempt.id,
        runId = attempt.runId,
        startedAt = attempt.startedAt,
        state =
            when (val revision = attempt.revision) {
              null -> TaskAttemptInProgressState(WorkJob.AttemptJob(attempt.id) in stuckJobs)
              else ->
                  TaskAttemptFinishedState(
                      Revision(
                          number = revision.number,
                          submittedAt = revision.submittedAt,
                          summary = revision.summary,
                          ciPassed = revision.ciPassed,
                          commitByRepository = revision.commitByRepository,
                      )
                  )
            },
    )

/** A cycle with a few counts, from its records. */
internal fun summarizeCycle(
    cycle: StoredCycle,
    tasks: List<StoredTask>,
    attempts: List<StoredAttempt>,
): CycleSummary {
  val attemptsByTask = attempts.groupBy { it.taskId }
  val stages = tasks.map { stageOf(it, cycle.state, attemptsByTask[it.id].orEmpty()) }
  return CycleSummary(
      id = cycle.id,
      index = CycleIndex(cycle.position),
      state = cycle.state,
      progressSummary =
          CycleProgressSummary(
              taskCount = tasks.size,
              inHumanReviewCount = stages.count { it == TaskStage.HumanReview },
              publishedCount = stages.count { it == TaskStage.Published },
          ),
  )
}
