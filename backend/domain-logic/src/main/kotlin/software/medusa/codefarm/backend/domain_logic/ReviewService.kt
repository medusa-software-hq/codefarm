package software.medusa.codefarm.backend.domain_logic

import software.medusa.codefarm.backend.channel.ChangeHerald
import software.medusa.codefarm.backend.core.AttemptTrigger
import software.medusa.codefarm.backend.core.InquiryId
import software.medusa.codefarm.backend.core.PersonId
import software.medusa.codefarm.backend.core.TaskAttemptId
import software.medusa.codefarm.backend.core.Verdict
import software.medusa.codefarm.backend.storage.AttemptStore
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.InquiryStore
import software.medusa.codefarm.backend.storage.ReviewStore
import software.medusa.codefarm.backend.storage.StoredCycle
import software.medusa.codefarm.backend.storage.TaskStore
import software.medusa.codefarm.backend.storage.Transaction

sealed interface AskInquiryOutcome {
  data class Asked(val id: InquiryId) : AskInquiryOutcome

  data object NoSuchAttempt : AskInquiryOutcome

  /** Only the attempt a person is reviewing now can be asked about: maybe the tab is stale. */
  data object NotInHumanReview : AskInquiryOutcome

  /** One question at a time: each sees the ones before, with their answers. */
  data object InquiryOpen : AskInquiryOutcome

  data object BlankQuestion : AskInquiryOutcome
}

sealed interface SubmitHumanReviewOutcome {
  data object Submitted : SubmitHumanReviewOutcome

  data object NoSuchAttempt : SubmitHumanReviewOutcome

  data object NotInHumanReview : SubmitHumanReviewOutcome

  /** The open question's run may still be using the workspace. */
  data object InquiryOpen : SubmitHumanReviewOutcome

  data object BlankFeedback : SubmitHumanReviewOutcome
}

/** The person's review: questions about the work, and their verdict on it. */
class ReviewService
internal constructor(
    private val db: Database,
    private val cycles: CycleStore,
    private val tasks: TaskStore,
    private val attempts: AttemptStore,
    private val reviews: ReviewStore,
    private val inquiries: InquiryStore,
    private val chain: TaskChain,
    private val herald: ChangeHerald,
) {
  /** Asks the agent a question about the attempt the person is reviewing. */
  fun askInquiry(caller: PersonId, id: TaskAttemptId, question: String): AskInquiryOutcome =
      db.transaction { tx ->
        when (val access = access(tx, caller, id)) {
          Access.NoSuchAttempt -> AskInquiryOutcome.NoSuchAttempt
          Access.NotInHumanReview -> AskInquiryOutcome.NotInHumanReview
          Access.InquiryOpen -> AskInquiryOutcome.InquiryOpen
          is Access.InHumanReview ->
              if (question.isBlank()) {
                AskInquiryOutcome.BlankQuestion
              } else {
                val inquiry = chain.startInquiry(tx, id, question.trim())
                tx.afterCommit { herald.announceCycleChange(access.cycle.id) }
                AskInquiryOutcome.Asked(inquiry)
              }
        }
      }

  /**
   * Records the person's verdict on the attempt: approval starts publication, and changes requested
   * start the next attempt, which sees the feedback and the questions asked.
   */
  fun submitHumanReview(
      caller: PersonId,
      id: TaskAttemptId,
      verdict: Verdict,
  ): SubmitHumanReviewOutcome = db.transaction { tx ->
    when (val access = access(tx, caller, id)) {
      Access.NoSuchAttempt -> SubmitHumanReviewOutcome.NoSuchAttempt
      Access.NotInHumanReview -> SubmitHumanReviewOutcome.NotInHumanReview
      Access.InquiryOpen -> SubmitHumanReviewOutcome.InquiryOpen
      is Access.InHumanReview ->
          if (verdict is Verdict.ChangesRequested && verdict.feedback.text.isBlank()) {
            SubmitHumanReviewOutcome.BlankFeedback
          } else {
            val review = reviews.insertHumanReview(tx, id, verdict)
            val task = access.records.task.id
            when (verdict) {
              Verdict.Approved -> chain.startPublication(tx, task)
              is Verdict.ChangesRequested ->
                  chain.startAttempt(tx, task, AttemptTrigger.HumanReviewTrigger(review))
            }
            tx.afterCommit { herald.announceCycleChange(access.cycle.id) }
            SubmitHumanReviewOutcome.Submitted
          }
    }
  }

  private sealed interface Access {
    data object NoSuchAttempt : Access

    data object NotInHumanReview : Access

    data object InquiryOpen : Access

    data class InHumanReview(val cycle: StoredCycle, val records: TaskRecords) : Access
  }

  /** Whether the attempt is the one the caller reviews now, under the cycle's lock. */
  private fun access(tx: Transaction, caller: PersonId, id: TaskAttemptId): Access {
    val cycle = attempts.findCycleOfAttempt(tx, id)?.let { cycles.lockCycle(tx, it) }
    if (cycle == null || cycle.owner != caller) return Access.NoSuchAttempt
    val attempt = attempts.listAttempts(tx, cycle.id).single { it.id == id }
    val records =
        CycleRecords(
                tasks = tasks.listTasks(tx, cycle.id),
                attempts = attempts.listAttempts(tx, cycle.id),
                aiReviewRounds = reviews.listAiReviewRounds(tx, cycle.id),
                humanReviews = reviews.listHumanReviews(tx, cycle.id),
                inquiries = inquiries.listInquiries(tx, cycle.id),
            )
            .let { all -> all.records(all.tasks.single { it.id == attempt.taskId }) }
    return when {
      records.attempts.last().id != id || stageOf(records, cycle.state) != TaskStage.HumanReview ->
          Access.NotInHumanReview
      records.inquiriesOf(attempt).any { it.answer == null } -> Access.InquiryOpen
      else -> Access.InHumanReview(cycle, records)
    }
  }
}
