package software.medusa.codefarm.backend.domain_logic

import software.medusa.codefarm.backend.core.AttemptTrigger
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.RunId
import software.medusa.codefarm.backend.core.TaskAttemptId
import software.medusa.codefarm.backend.core.Verdict
import software.medusa.codefarm.backend.storage.AttemptStore
import software.medusa.codefarm.backend.storage.InquiryStore
import software.medusa.codefarm.backend.storage.ReadTransaction
import software.medusa.codefarm.backend.storage.ReviewStore
import software.medusa.codefarm.backend.storage.RunStore
import software.medusa.codefarm.backend.storage.TaskStore
import software.medusa.codefarm.backend.storage.WorkspaceStore

/** Reads what the implementer's runs need, inside a caller's transaction. */
internal class ContextReader(
    private val tasks: TaskStore,
    private val attempts: AttemptStore,
    private val runs: RunStore,
    private val workspaces: WorkspaceStore,
    private val reviews: ReviewStore,
    private val inquiries: InquiryStore,
) {
  /** The attempt's context, whether it's pending or submitted; null if it's gone. */
  fun attemptContext(tx: ReadTransaction, cycle: CycleId, id: TaskAttemptId): AttemptContext? {
    val cycleAttempts = attempts.listAttempts(tx, cycle)
    val attempt = cycleAttempts.firstOrNull { it.id == id } ?: return null
    val cycleTasks = tasks.listTasks(tx, cycle).associateBy { it.id }
    val task = cycleTasks.getValue(attempt.taskId)
    return AttemptContext(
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
        rework = reworkOf(tx, cycle, attempt.trigger),
    )
  }

  /** What the review that started an attempt asked for; null for an initial attempt. */
  private fun reworkOf(tx: ReadTransaction, cycle: CycleId, trigger: AttemptTrigger): Rework? {
    val (subject, verdict, byPerson) =
        when (trigger) {
          AttemptTrigger.InitialAttempt -> return null
          is AttemptTrigger.AiReviewTrigger ->
              reviews
                  .listAiReviewRounds(tx, cycle)
                  .single { it.id == trigger.roundId }
                  .let { Triple(it.subjectAttemptId, it.verdict, false) }
          is AttemptTrigger.HumanReviewTrigger ->
              reviews
                  .listHumanReviews(tx, cycle)
                  .single { it.id == trigger.reviewId }
                  .let { Triple(it.subjectAttemptId, it.verdict, true) }
        }
    val revision =
        checkNotNull(attempts.listAttempts(tx, cycle).single { it.id == subject }.revision)
    return Rework(
        revisionNumber = revision.number,
        summary = revision.summary,
        feedback = (verdict as Verdict.ChangesRequested).feedback.text,
        byPerson = byPerson,
        inquiries = answeredInquiries(tx, cycle, subject),
    )
  }

  /** The generation of the workspace [run] last worked in; null if it never did. */
  fun runWorkspaceGeneration(tx: ReadTransaction, run: RunId): Int? =
      runs.getWorkspaceGeneration(tx, run.value)

  /** The questions asked about the attempt, in order, with their answers. */
  fun answeredInquiries(tx: ReadTransaction, cycle: CycleId, subject: TaskAttemptId) =
      inquiries
          .listInquiries(tx, cycle)
          .filter { it.subjectAttemptId == subject }
          .map { AnsweredInquiry(it.id, it.question, it.answer) }
}
