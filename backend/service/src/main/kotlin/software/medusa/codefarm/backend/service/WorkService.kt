package software.medusa.codefarm.backend.service

import java.time.Duration
import java.time.Instant
import software.medusa.codefarm.backend.channel.ChangeHerald
import software.medusa.codefarm.backend.core.AiReviewRoundId
import software.medusa.codefarm.backend.core.AttemptTrigger
import software.medusa.codefarm.backend.core.CiState
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.JobId
import software.medusa.codefarm.backend.core.RepositoryId
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.RunId
import software.medusa.codefarm.backend.core.TaskAttemptId
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.core.Verdict
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.storage.AttemptStore
import software.medusa.codefarm.backend.storage.CiStore
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.JobStore
import software.medusa.codefarm.backend.storage.ReadTransaction
import software.medusa.codefarm.backend.storage.RepositoryStore
import software.medusa.codefarm.backend.storage.ReviewStore
import software.medusa.codefarm.backend.storage.RunStore
import software.medusa.codefarm.backend.storage.StoredJobClaim
import software.medusa.codefarm.backend.storage.StoredWorkspace
import software.medusa.codefarm.backend.storage.TaskStore
import software.medusa.codefarm.backend.storage.WorkspaceStore

/**
 * A job a worker holds. It plays the part for a worker that the caller plays for a controller:
 * every write the handler asks for checks it.
 */
class JobClaim internal constructor(internal val stored: StoredJobClaim) {
  val id: JobId
    get() = stored.id

  val job: WorkJob
    get() = stored.job

  /** How many times the job failed before. */
  val tries: Int
    get() = stored.tries
}

/**
 * What job handlers call: claiming jobs, and completing the work they do. Services are grouped by
 * who calls them, so this one grows with each kind of job.
 */
@Suppress("TooManyFunctions")
class WorkService
internal constructor(
    private val db: Database,
    private val jobs: JobStore,
    private val cycles: CycleStore,
    private val tasks: TaskStore,
    private val attempts: AttemptStore,
    private val runs: RunStore,
    private val repositories: RepositoryStore,
    private val workspaces: WorkspaceStore,
    private val ci: CiStore,
    private val reviews: ReviewStore,
    private val chain: TaskChain,
    private val herald: ChangeHerald,
) {
  /** Claims the oldest due job for [lease]; null if there is none. */
  fun claimJob(lease: Duration): JobClaim? = db.transaction { tx ->
    jobs.claim(tx, lease)?.let(::JobClaim)
  }

  /** Extends the lease; false if it was lost, and the worker must drop the job. */
  fun renewLease(claim: JobClaim, lease: Duration): Boolean = db.transaction { tx ->
    jobs.renew(tx, claim.stored, lease)
  }

  /** Ends a job that turned out to have nothing to do, such as one whose entity is gone. */
  fun finishJob(claim: JobClaim) {
    db.transaction { tx -> jobs.finish(tx, claim.stored) }
  }

  /** Gives the job back after a failure, to be tried again after a backoff. */
  fun failJob(claim: JobClaim, error: String) {
    val retryAt = Instant.now().plus(backoffAfter(claim.tries))
    db.transaction { tx -> jobs.fail(tx, claim.stored, error.take(maxErrorLength), retryAt) }
  }

  /** Gives the job back as the worker stops, without counting a try. */
  fun releaseJob(claim: JobClaim) {
    db.transaction { tx -> jobs.release(tx, claim.stored) }
  }

  /** What a pending attempt's handler needs; null if the attempt is gone or submitted. */
  fun getAttemptContext(id: TaskAttemptId): AttemptContext? = db.readSnapshot { tx ->
    val cycle = attempts.findCycleOfAttempt(tx, id) ?: return@readSnapshot null
    val cycleAttempts = attempts.listAttempts(tx, cycle)
    val attempt = cycleAttempts.single { it.id == id }
    if (attempt.revision != null) return@readSnapshot null
    val cycleTasks = tasks.listTasks(tx, cycle).associateBy { it.id }
    val task = cycleTasks.getValue(attempt.taskId)
    AttemptContext(
        attemptId = id,
        runId = attempt.runId,
        taskId = task.id,
        title = task.title,
        spec = task.spec,
        branch = task.branch,
        trigger = attempt.trigger,
        repositories =
            task.repositories.map { repository ->
              TaskRepositoryContext(
                  repository.name,
                  repository.pullRequest?.let {
                    PullRequestContext(it.number, it.title, it.description, it.lastPushedCommit)
                  },
              )
            },
        dependencies =
            task.dependsOn.mapNotNull(cycleTasks::get).map { dependency ->
              DependencyContext(
                  dependency.title,
                  dependency.branch,
                  dependency.repositories.map { it.name },
              )
            },
        workspace =
            workspaces
                .getWorkspace(tx, task.id)
                ?.takeIf { it.live }
                ?.let { WorkspaceLink(it.generation, it.provider, it.externalRef) },
        runWorkspaceGeneration = runs.getWorkspaceGeneration(tx, attempt.runId.value),
    )
  }

  /** The generation of the task's last workspace, live or collected; 0 if it never had one. */
  fun lastWorkspaceGeneration(task: TaskId): Int = db.readSnapshot { tx ->
    workspaces.getWorkspace(tx, task)?.generation ?: 0
  }

  /** Records the task's workspace, and that the run works in it. */
  fun recordWorkspace(claim: JobClaim, task: TaskId, run: RunId, link: WorkspaceLink) {
    db.transaction { tx ->
      jobs.checkHeld(tx, claim.stored)
      workspaces.setWorkspace(
          tx,
          task,
          StoredWorkspace(link.generation, link.provider, link.externalRef, live = true),
      )
      runs.setWorkspaceGeneration(tx, run.value, link.generation)
    }
  }

  /** Records that the task's workspace is gone, so the next run gets a new generation. */
  fun recordWorkspaceCollected(claim: JobClaim, task: TaskId, link: WorkspaceLink) {
    db.transaction { tx ->
      jobs.checkHeld(tx, claim.stored)
      workspaces.setWorkspace(
          tx,
          task,
          StoredWorkspace(link.generation, link.provider, link.externalRef, live = false),
      )
    }
  }

  /**
   * Records the task's pull request in the repository, opened or updated, and its pushed commit.
   */
  fun recordPullRequest(
      claim: JobClaim,
      task: TaskId,
      repository: RepositoryName,
      pullRequest: PullRequestContext,
  ) {
    db.transaction { tx ->
      jobs.checkHeld(tx, claim.stored)
      val cycle = cycles.lockCycleOf(tx, task) ?: return@transaction
      val id = checkNotNull(repositories.findRepository(tx, repository)).id
      tasks.setPullRequest(
          tx,
          task,
          id,
          pullRequest.number,
          pullRequest.title,
          pullRequest.description,
      )
      pullRequest.lastPushedCommit?.let { tasks.setLastPushedCommit(tx, task, id, it) }
      tx.afterCommit { herald.announceCycleChange(cycle.id) }
    }
  }

  /** Whether the attempt could submit now: [CompleteAttemptOutcome.Completed] if it could. */
  fun checkSubmission(id: TaskAttemptId, ignoreCi: Boolean): CompleteAttemptOutcome =
      db.readSnapshot { tx ->
        when (val decision = decideSubmission(tx, id, ignoreCi)) {
          is Submission.Refused -> decision.outcome
          is Submission.Ready -> CompleteAttemptOutcome.Completed
        }
      }

  /**
   * Submits the attempt with [summary], recording the last pushed commit of every pull request as
   * its revision, and ends the job. Refused while CI isn't green on all of them, unless [ignoreCi].
   */
  fun completeAttempt(
      claim: JobClaim,
      id: TaskAttemptId,
      summary: String,
      ignoreCi: Boolean,
  ): CompleteAttemptOutcome = db.transaction { tx ->
    val cycle = attempts.findCycleOfAttempt(tx, id)?.let { cycles.lockCycle(tx, it) }
    val decision = decideSubmission(tx, id, ignoreCi)
    when {
      cycle == null || decision == Submission.Refused(CompleteAttemptOutcome.Gone) -> {
        jobs.finish(tx, claim.stored)
        CompleteAttemptOutcome.Gone
      }
      decision is Submission.Refused -> decision.outcome
      decision is Submission.Ready -> {
        jobs.finish(tx, claim.stored)
        attempts.markSubmitted(tx, id, summary, decision.ciPassed, decision.commits)
        // In v1 an attempt a person asked for goes straight back to them
        if (decision.trigger !is AttemptTrigger.HumanReviewTrigger) chain.startAiReview(tx, id)
        tx.afterCommit { herald.announceCycleChange(cycle.id) }
        CompleteAttemptOutcome.Completed
      }
      else -> error("Unreachable")
    }
  }

  private sealed interface Submission {
    data class Refused(val outcome: CompleteAttemptOutcome) : Submission

    data class Ready(
        val trigger: AttemptTrigger,
        val ciPassed: Boolean,
        val commits: Map<RepositoryId, CommitHash>,
    ) : Submission
  }

  private fun decideSubmission(
      tx: ReadTransaction,
      id: TaskAttemptId,
      ignoreCi: Boolean,
  ): Submission {
    val gone = Submission.Refused(CompleteAttemptOutcome.Gone)
    val cycle = attempts.findCycleOfAttempt(tx, id) ?: return gone
    val attempt = attempts.listAttempts(tx, cycle).single { it.id == id }
    if (attempt.revision != null) return gone
    val task = tasks.listTasks(tx, cycle).single { it.id == attempt.taskId }
    val pushed =
        task.repositories.mapNotNull { repository ->
          repository.pullRequest?.lastPushedCommit?.let { repository to it }
        }
    if (pushed.isEmpty()) {
      return Submission.Refused(
          CompleteAttemptOutcome.NothingPushed(task.repositories.map { it.name })
      )
    }
    val states = pushed.associate { (repository, commit) ->
      repository.name to ci.getCiState(tx, repository.id, commit)?.state
    }
    val ciPassed = states.values.all { it == CiState.Success }
    if (!ciPassed && !ignoreCi) {
      return Submission.Refused(CompleteAttemptOutcome.CiNotGreen(states))
    }
    return Submission.Ready(
        attempt.trigger,
        ciPassed,
        pushed.associate { (repository, commit) -> repository.id to commit },
    )
  }

  /** What a running AI review round's handler needs; null if the round is gone or decided. */
  fun getAiReviewContext(id: AiReviewRoundId): AiReviewContext? = db.readSnapshot { tx ->
    val cycle = reviews.findCycleOfAiReviewRound(tx, id) ?: return@readSnapshot null
    val rounds = reviews.listAiReviewRounds(tx, cycle)
    val round = rounds.single { it.id == id }
    if (round.verdict != null) return@readSnapshot null
    val cycleAttempts = attempts.listAttempts(tx, cycle).associateBy { it.id }
    val subject = cycleAttempts.getValue(round.subjectAttemptId)
    val revision = checkNotNull(subject.revision)
    val task = tasks.listTasks(tx, cycle).single { it.id == subject.taskId }
    AiReviewContext(
        roundId = id,
        runId = round.runId,
        title = task.title,
        spec = task.spec,
        branch = task.branch,
        revisionNumber = revision.number,
        summary = revision.summary,
        ciPassed = revision.ciPassed,
        repositories =
            task.repositories.mapNotNull { repository ->
              revision.commitByRepository[repository.name]?.let { commit ->
                ReviewedRepository(
                    repository.name,
                    repository.pullRequest?.let {
                      PullRequestContext(it.number, it.title, it.description, it.lastPushedCommit)
                    },
                    commit,
                )
              }
            },
        earlierRounds =
            rounds
                .filter { cycleAttempts[it.subjectAttemptId]?.taskId == task.id && it.id != id }
                .mapNotNull { earlier ->
                  val verdict =
                      earlier.verdict as? Verdict.ChangesRequested ?: return@mapNotNull null
                  val number = cycleAttempts[earlier.subjectAttemptId]?.revision?.number ?: 0
                  EarlierRound(number, verdict.feedback.text)
                },
    )
  }

  /**
   * Records the round's verdict and ends the job; changes requested start the next attempt, which
   * sees the feedback.
   */
  fun completeAiReview(
      claim: JobClaim,
      id: AiReviewRoundId,
      verdict: Verdict,
  ): CompleteAiReviewOutcome = db.transaction { tx ->
    val cycle = reviews.findCycleOfAiReviewRound(tx, id)?.let { cycles.lockCycle(tx, it) }
    val round = cycle?.let { reviews.listAiReviewRounds(tx, it.id).single { r -> r.id == id } }
    jobs.finish(tx, claim.stored)
    if (cycle == null || round == null || round.verdict != null) {
      return@transaction CompleteAiReviewOutcome.Gone
    }
    reviews.decideAiReviewRound(tx, id, verdict)
    if (verdict is Verdict.ChangesRequested) {
      val task =
          attempts.listAttempts(tx, cycle.id).single { it.id == round.subjectAttemptId }.taskId
      chain.startAttempt(tx, task, AttemptTrigger.AiReviewTrigger(id))
    }
    tx.afterCommit { herald.announceCycleChange(cycle.id) }
    CompleteAiReviewOutcome.Completed
  }

  /** When the next job that isn't due now will be, if any. */
  fun nextDueAt(): Instant? = db.readSnapshot { tx -> jobs.nextDueAt(tx) }

  private companion object {
    const val maxErrorLength = 4000
  }
}

private val firstBackoff = Duration.ofSeconds(30)
private val maxBackoff = Duration.ofHours(1)
private const val maxBackoffDoublings = 7

/** 30s, 1 min, 2 min… doubling with each failure, up to an hour. */
internal fun backoffAfter(tries: Int): Duration =
    firstBackoff
        .multipliedBy(1L shl tries.coerceIn(0, maxBackoffDoublings))
        .coerceAtMost(maxBackoff)
