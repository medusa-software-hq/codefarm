package software.medusa.codefarm.backend.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Where a cycle is in a person's sequence. The current cycle is [Stopped], [Running] or [Done];
 * [Past] ones came before it and [Draft] ones come after.
 */
@Serializable
enum class CycleState {
  @SerialName("past") Past,
  @SerialName("stopped") Stopped,
  @SerialName("running") Running,
  @SerialName("done") Done,
  @SerialName("draft") Draft;

  /** Whether this is the state of a person's current cycle. */
  val isCurrent: Boolean
    get() = this == Stopped || this == Running || this == Done
}

/** How a review, AI or human, ends. */
@Serializable
sealed interface Verdict {
  /** The work is good. */
  @Serializable @SerialName("approved") data object Approved : Verdict

  /** The work needs another attempt, which sees [feedback]. */
  @Serializable
  @SerialName("changesRequested")
  data class ChangesRequested(val feedback: Feedback) : Verdict
}

/** What started an attempt. */
sealed interface AttemptTrigger {
  /** The task's first attempt, started once its dependencies were published. */
  data object InitialAttempt : AttemptTrigger

  /** An AI review round that requested changes. */
  data class AiReviewTrigger(val roundId: AiReviewRoundId) : AttemptTrigger

  /** A person's review that requested changes. */
  data class HumanReviewTrigger(val reviewId: HumanReviewId) : AttemptTrigger
}

/** The CI state of a pushed commit, as GitHub last reported it. */
@Serializable
enum class CiState {
  @SerialName("pending") Pending,
  @SerialName("success") Success,
  @SerialName("failure") Failure,
}
