package software.medusa.codefarm.backend.service

import software.medusa.codefarm.backend.core.AttemptTrigger
import software.medusa.codefarm.backend.core.CiState
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.TaskAttemptId
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.core.TaskRunId

/** The task's pull request in a repository, as recorded. */
data class PullRequestContext(
    val number: Int,
    val title: String,
    val description: String,
    val lastPushedCommit: CommitHash?,
)

/** One of the task's repositories, in order. */
data class TaskRepositoryContext(val name: RepositoryName, val pullRequest: PullRequestContext?)

/** A published task this one depends on: its work is on [branch] in [repositories]. */
data class DependencyContext(
    val title: String,
    val branch: String,
    val repositories: List<RepositoryName>,
)

/** The link to the VM the task's agent works in. */
data class WorkspaceLink(val generation: Int, val provider: String, val externalRef: String)

/** What an attempt's handler needs, read when it starts. */
data class AttemptContext(
    val attemptId: TaskAttemptId,
    val runId: TaskRunId,
    val taskId: TaskId,
    val title: String,
    val spec: String,
    val branch: String,
    val trigger: AttemptTrigger,
    val repositories: List<TaskRepositoryContext>,
    val dependencies: List<DependencyContext>,
    /** The task's workspace, unless it never had one or it was collected. */
    val workspace: WorkspaceLink?,
    /** The generation of the workspace this run last worked in; null if it never did. */
    val runWorkspaceGeneration: Int?,
)

sealed interface CompleteAttemptOutcome {
  data object Completed : CompleteAttemptOutcome

  /** Every repository the attempt changed must have a pull request with a pushed commit. */
  data class NothingPushed(val repositories: List<RepositoryName>) : CompleteAttemptOutcome

  /** CI must be green on every last pushed commit, unless the agent says why not. */
  data class CiNotGreen(val states: Map<RepositoryName, CiState?>) : CompleteAttemptOutcome

  /** The attempt was gone or submitted already; the job ended. */
  data object Gone : CompleteAttemptOutcome
}
