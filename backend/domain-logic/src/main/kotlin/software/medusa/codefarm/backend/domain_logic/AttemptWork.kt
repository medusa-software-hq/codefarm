package software.medusa.codefarm.backend.domain_logic

import software.medusa.codefarm.backend.core.AiReviewRoundId
import software.medusa.codefarm.backend.core.AiReviewRunId
import software.medusa.codefarm.backend.core.AttemptTrigger
import software.medusa.codefarm.backend.core.CiState
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.InquiryId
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
    /** What the review that started it asked for; null for the initial attempt. */
    val rework: Rework? = null,
)

/** A review's request for changes on a revision, which the next attempt works from. */
data class Rework(
    val revisionNumber: Int,
    val summary: String,
    val feedback: String,
    /** Whether the person asked, rather than the AI reviewer. */
    val byPerson: Boolean,
    /** What the person asked about the revision before, with the answers. */
    val inquiries: List<AnsweredInquiry>,
)

/** A question about an attempt, and its answer once there is one. */
data class AnsweredInquiry(val id: InquiryId, val question: String, val answer: String?)

sealed interface CompleteAttemptOutcome {
  data object Completed : CompleteAttemptOutcome

  /** Every repository the attempt changed must have a pull request with a pushed commit. */
  data class NothingPushed(val repositories: List<RepositoryName>) : CompleteAttemptOutcome

  /** CI must be green on every last pushed commit, unless the agent says why not. */
  data class CiNotGreen(val states: Map<RepositoryName, CiState?>) : CompleteAttemptOutcome

  /** The attempt was gone or submitted already; the job ended. */
  data object Gone : CompleteAttemptOutcome
}

/** A repository of a reviewed revision: its pull request, and the commit under review. */
data class ReviewedRepository(
    val name: RepositoryName,
    val pullRequest: PullRequestContext?,
    val commit: CommitHash,
)

/** What an earlier round on the same task asked for. */
data class EarlierRound(val revisionNumber: Int, val feedback: String)

/** What an AI review round's handler needs, read when it starts. */
data class AiReviewContext(
    val roundId: AiReviewRoundId,
    val runId: AiReviewRunId,
    val title: String,
    val spec: String,
    val branch: String,
    val revisionNumber: Int,
    val summary: String,
    val ciPassed: Boolean,
    val repositories: List<ReviewedRepository>,
    val earlierRounds: List<EarlierRound>,
)

sealed interface CompleteAiReviewOutcome {
  data object Completed : CompleteAiReviewOutcome

  /** The round was gone or decided already; the job ended. */
  data object Gone : CompleteAiReviewOutcome
}
