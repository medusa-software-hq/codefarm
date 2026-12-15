package software.medusa.codefarm.backend.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What a row of the jobs table asks for, stored as JSONB. It names its entity by ID, with no
 * foreign key: a handler whose entity is gone finishes the job as a no-op.
 *
 * A new version reads what an older one saved, so a change here adds first and removes in a later
 * deploy.
 */
@Serializable
sealed interface WorkJob {
  /** Runs the attempt's agent run until it submits. */
  @Serializable @SerialName("attempt") data class AttemptJob(val attemptId: TaskAttemptId) : WorkJob

  /** Runs the reviewer until it gives a verdict. */
  @Serializable
  @SerialName("aiReview")
  data class AiReviewJob(val roundId: AiReviewRoundId) : WorkJob

  /** Runs the answer-mode run until it answers. */
  @Serializable @SerialName("inquiry") data class InquiryJob(val inquiryId: InquiryId) : WorkJob

  /** Takes the task's pull requests out of draft. */
  @Serializable @SerialName("publish") data class PublishJob(val taskId: TaskId) : WorkJob
}
