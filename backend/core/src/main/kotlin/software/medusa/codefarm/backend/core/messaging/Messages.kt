package software.medusa.codefarm.backend.core.messaging

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import software.medusa.codefarm.backend.core.inquiry.InquiryId

/**
 * Something that may need background work. It only names it: whether the work is still needed, and
 * whether a worker is on it already, the database tells. So a job that comes twice does no harm,
 * and one that's lost is published again by a reconciliation.
 *
 * Messages have it in JSON, so an older version may be the one to read it.
 */
@Serializable
sealed interface Job {
  @Serializable
  @SerialName("answerInquiry")
  data class AnswerInquiry(val inquiryId: InquiryId) : Job
}

/** Asks a worker to publish a job for all work that's waiting, or whose worker is gone. */
data object ReconciliationRequest
