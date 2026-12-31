package software.medusa.codefarm.backend.core.inquiry

import java.time.Instant
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import software.medusa.codefarm.backend.core.serialization.InstantSerializer
import software.medusa.codefarm.backend.core.serialization.UuidSerializer

/** Which inquiry. */
@Serializable
@JvmInline
value class InquiryId(@Serializable(with = UuidSerializer::class) val value: UUID)

/**
 * A question for the language model, with a single answer. Temporary: it stands in for heavy work
 * that needs a worker. The API answers with it as it is, so the browser gets all of its fields.
 */
@Serializable
data class Inquiry(
    val id: InquiryId,
    val question: String,
    @Serializable(with = InstantSerializer::class) val askedAt: Instant,
    val state: InquiryState,
    /** How many times a worker started answering it. */
    val tryCount: Int,
)

/** How far an inquiry got. In JSON, told apart by its `type`. */
@Serializable
sealed interface InquiryState {
  /** No worker is on it, or the one that was is gone. */
  @Serializable @SerialName("waiting") data object Waiting : InquiryState

  /** A worker is on it. */
  @Serializable @SerialName("inProgress") data object InProgress : InquiryState

  @Serializable @SerialName("answered") data class Answered(val answer: String) : InquiryState

  /** It was tried as often as it may be. Why each try failed is in the logs. */
  @Serializable @SerialName("failed") data object Failed : InquiryState
}
