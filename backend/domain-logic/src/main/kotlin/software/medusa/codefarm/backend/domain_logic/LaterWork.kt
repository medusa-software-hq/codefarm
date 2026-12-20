package software.medusa.codefarm.backend.domain_logic

import software.medusa.codefarm.backend.channel.ChangeHerald
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.InquiryId
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.core.TaskRunId
import software.medusa.codefarm.backend.storage.AttemptStore
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.InquiryStore
import software.medusa.codefarm.backend.storage.JobStore
import software.medusa.codefarm.backend.storage.ReviewStore
import software.medusa.codefarm.backend.storage.TaskStore

/** What an inquiry's handler needs: the attempt it asks about, and the situation around it. */
data class InquiryContext(
    val inquiryId: InquiryId,
    val runId: TaskRunId,
    /** The generation of the workspace the inquiry's run last worked in; null if it never did. */
    val runWorkspaceGeneration: Int?,
    /** The attempt asked about, which the answer-mode run continues from. */
    val subject: AttemptContext,
    val revisionNumber: Int,
    /**
     * Whether the AI reviewer approved the revision, rather than a person's request starting it.
     */
    val aiApproved: Boolean,
    val earlierInquiries: List<AnsweredInquiry>,
    val question: String,
)

/** A task's pull request, to take out of draft. */
data class PublishedPullRequest(val repository: RepositoryName, val number: Int)

/** Inquiries' answers and publications: the work that follows the person's review. */
class LaterWorkService
internal constructor(
    private val db: Database,
    private val jobs: JobStore,
    private val cycles: CycleStore,
    private val tasks: TaskStore,
    private val attempts: AttemptStore,
    private val reviews: ReviewStore,
    private val inquiries: InquiryStore,
    private val contexts: ContextReader,
    private val chain: TaskChain,
    private val herald: ChangeHerald,
) {
  /** What an open inquiry's handler needs; null if it's gone or answered. */
  fun getInquiryContext(id: InquiryId): InquiryContext? = db.readSnapshot { tx ->
    val cycle = inquiries.findCycleOfInquiry(tx, id) ?: return@readSnapshot null
    val inquiry = inquiries.listInquiries(tx, cycle).single { it.id == id }
    if (inquiry.answer != null) return@readSnapshot null
    val subject = contexts.attemptContext(tx, cycle, inquiry.subjectAttemptId)
    val revision =
        attempts.listAttempts(tx, cycle).single { it.id == inquiry.subjectAttemptId }.revision
    if (subject == null || revision == null) return@readSnapshot null
    InquiryContext(
        inquiryId = id,
        runId = inquiry.runId,
        runWorkspaceGeneration = contexts.runWorkspaceGeneration(tx, inquiry.runId),
        subject = subject,
        revisionNumber = revision.number,
        aiApproved =
            reviews.listAiReviewRounds(tx, cycle).any { it.subjectAttemptId == subject.attemptId },
        earlierInquiries =
            contexts.answeredInquiries(tx, cycle, subject.attemptId).filter {
              it.id != id && it.answer != null
            },
        question = inquiry.question,
    )
  }

  /** Copies the answer onto the inquiry and ends the job. */
  fun completeInquiry(claim: JobClaim, id: InquiryId, answer: String) {
    db.transaction { tx ->
      val cycle = inquiries.findCycleOfInquiry(tx, id)?.let { cycles.lockCycle(tx, it) }
      jobs.finish(tx, claim.stored)
      if (cycle != null) {
        inquiries.answerInquiry(tx, id, answer)
        tx.afterCommit { herald.announceCycleChange(cycle.id) }
      }
    }
  }

  /** The task's pull requests to publish; null if it's gone or published already. */
  fun getPublication(task: TaskId): List<PublishedPullRequest>? = db.readSnapshot { tx ->
    val cycle = cycles.findCycleOfTask(tx, task) ?: return@readSnapshot null
    val stored = tasks.listTasks(tx, cycle).single { it.id == task }
    if (stored.isPublished) return@readSnapshot null
    stored.repositories.mapNotNull { repository ->
      repository.pullRequest?.let { PublishedPullRequest(repository.name, it.number) }
    }
  }

  /**
   * Records the publication and ends the job. A running cycle starts the tasks it made ready, and
   * the publication of its last task marks it done.
   */
  fun completePublication(claim: JobClaim, task: TaskId) {
    db.transaction { tx ->
      val cycle = cycles.lockCycleOf(tx, task)
      jobs.finish(tx, claim.stored)
      if (cycle == null) return@transaction
      tasks.markPublished(tx, task)
      if (cycle.state == CycleState.Running) chain.startReadyTasks(tx, cycle.id)
      val allPublished = tasks.listTasks(tx, cycle.id).all { it.isPublished }
      if (allPublished && cycle.state in setOf(CycleState.Running, CycleState.Stopped)) {
        cycles.setState(tx, cycle.id, CycleState.Done)
      }
      tx.afterCommit { herald.announceCycleChange(cycle.id) }
    }
  }
}
