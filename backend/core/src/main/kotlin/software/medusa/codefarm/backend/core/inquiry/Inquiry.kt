package software.medusa.codefarm.backend.core.inquiry

import java.time.Instant
import java.util.UUID

/** Which inquiry. */
@JvmInline value class InquiryId(val value: UUID)

/**
 * A question for the language model, with a single answer. Temporary: it stands in for heavy work
 * that needs a worker.
 */
data class Inquiry(
    val id: InquiryId,
    val question: String,
    val askedAt: Instant,
    val state: InquiryState,
    /** How many times a worker started answering it. */
    val tryCount: Int,
)

/** How far an inquiry got. */
sealed interface InquiryState {
  /** No worker is on it, or the one that was is gone. */
  data object Waiting : InquiryState

  /** A worker is on it. */
  data object InProgress : InquiryState

  data class Answered(val answer: String) : InquiryState

  /** It was tried as often as it may be. */
  data class Failed(val failure: String) : InquiryState
}
