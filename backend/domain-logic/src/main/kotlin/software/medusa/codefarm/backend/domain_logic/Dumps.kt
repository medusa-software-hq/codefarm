package software.medusa.codefarm.backend.domain_logic

import java.time.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import software.medusa.codefarm.backend.core.AiReviewRunId
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.TaskAttemptId
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.core.TaskRunId

// What services return to the API: snapshots of stateful things (…Dump) and the immutable values
// inside them. Every sealed subtype has an explicit @SerialName, as the default is the class's full
// name, which moving it would change

/** An [Instant] as ISO 8601. */
object InstantSerializer : KSerializer<Instant> {
  override val descriptor = PrimitiveSerialDescriptor("java.time.Instant", PrimitiveKind.STRING)

  override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(value.toString())

  override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}

/** Where a cycle is in its owner's sequence, from 1. */
@Serializable @JvmInline value class CycleIndex(val value: Int)

/** A cycle, as the person's list of them shows it. */
@Serializable
data class CycleSummary(
    val id: CycleId,
    val index: CycleIndex,
    val state: CycleState,
    val progressSummary: CycleProgressSummary,
)

@Serializable
data class CycleProgressSummary(
    val taskCount: Int,
    /** "Waiting for you". */
    val inHumanReviewCount: Int,
    val publishedCount: Int,
)

/** One cycle whole: the board and the task panel are drawn from it. Run items stay out. */
@Serializable
data class CycleDump(
    val id: CycleId,
    val index: CycleIndex,
    val state: CycleState,
    /** In the order the tasks were added. */
    val taskDumpById: Map<TaskId, TaskDump>,
)

/** What a person wrote for a task, and its place in the graph. */
@Serializable
data class TaskDefinition(
    val title: String,
    val spec: String,
    /** Where its work goes, in each of its repositories. */
    val branch: String,
    /** In order. */
    val repositories: List<RepositoryName>,
    /** The tasks it waits for. */
    val dependencies: List<TaskId>,
)

/** Where a task is, as a person perceives it; derived by the server, never stored. */
@Serializable
enum class TaskStage {
  /** Not started, in a cycle that isn't running. */
  @SerialName("draft") Draft,

  /** Not started, in a running cycle: waiting for its dependencies to be published. */
  @SerialName("waiting") Waiting,

  /** An attempt is under way. */
  @SerialName("work") Work,
  @SerialName("aiReview") AiReview,
  @SerialName("humanReview") HumanReview,
  @SerialName("publication") Publication,
  @SerialName("published") Published,
}

@Serializable
data class TaskDump(
    val id: TaskId,
    val definition: TaskDefinition,
    val stage: TaskStage,
    /** Null while it's pending. */
    val executionDump: TaskExecutionDump?,
)

@Serializable
data class TaskExecutionDump(
    val pullRequestDumpByRepository: Map<RepositoryName, PullRequestDump>,
    val initialAttemptDump: TaskAttemptDump,
    /** Null until the initial attempt submits. */
    val aiReviewDump: AiReviewDump?,
    /** Null until the AI approves. */
    val humanReviewDump: HumanReviewDump?,
    /** Null until the person approves. */
    val publicationDump: PublicationDump?,
)

@Serializable
data class PullRequestDump(val number: Int, val title: String, val description: String)

@Serializable
data class TaskAttemptDump(
    val id: TaskAttemptId,
    val runId: TaskRunId,
    @Serializable(with = InstantSerializer::class) val startedAt: Instant,
    val state: TaskAttemptState,
)

@Serializable sealed interface TaskAttemptState

/** [stuck]: the job behind it stopped retrying. */
@Serializable
@SerialName("inProgress")
data class TaskAttemptInProgressState(val stuck: Boolean) : TaskAttemptState

@Serializable
@SerialName("finished")
data class TaskAttemptFinishedState(val revision: Revision) : TaskAttemptState

/** What a submitted attempt left; never changes. [ciPassed] is a fact about that moment. */
@Serializable
data class Revision(
    /** 1, 2, 3… within the task. */
    val number: Int,
    @Serializable(with = InstantSerializer::class) val submittedAt: Instant,
    /** The agent's. */
    val summary: String,
    val ciPassed: Boolean,
    val commitByRepository: Map<RepositoryName, CommitHash>,
)

@Serializable data class AiReviewDump(val roundDumps: List<AiReviewRoundDump>)

@Serializable
data class AiReviewRoundDump(
    val reviewedRevision: Revision,
    val runId: AiReviewRunId,
    val state: AiReviewState,
)

@Serializable data class HumanReviewDump(val roundDumps: List<HumanReviewRoundDump>)

@Serializable
data class HumanReviewRoundDump(
    val reviewedRevision: Revision,
    val inquiryDumps: List<InquiryDump>,
    val state: HumanReviewState,
)

@Serializable
data class InquiryDump(val questionMessage: String, val runId: TaskRunId, val state: InquiryState)

@Serializable sealed interface InquiryState

@Serializable
@SerialName("running")
data class InquiryRunningState(val stuck: Boolean) : InquiryState

@Serializable
@SerialName("answered")
data class InquiryAnsweredState(val answerMessage: String) : InquiryState

@Serializable sealed interface AiReviewState

@Serializable sealed interface HumanReviewState

/** How both kinds of review end, with the same meaning. */
@Serializable sealed interface ReviewCompletedState : AiReviewState, HumanReviewState

@Serializable
@SerialName("running")
data class AiReviewRunningState(val stuck: Boolean) : AiReviewState

@Serializable @SerialName("inReview") data object HumanReviewInReviewState : HumanReviewState

@Serializable @SerialName("approved") data object ReviewApprovedState : ReviewCompletedState

@Serializable
@SerialName("changesRequested")
data class ReviewRequestedChangesState(
    val changeRequestMessage: String,
    val followUpAttemptDump: TaskAttemptDump,
) : ReviewCompletedState

@Serializable data class PublicationDump(val state: PublicationState)

@Serializable sealed interface PublicationState

@Serializable
@SerialName("inProgress")
data class PublicationInProgressState(val stuck: Boolean) : PublicationState

@Serializable
@SerialName("finished")
data class PublicationFinishedState(
    @Serializable(with = InstantSerializer::class) val finishedAt: Instant
) : PublicationState

/** A repository of the global list. */
@Serializable
data class RepositoryDump(
    val name: RepositoryName,
    /** Whether a task that wasn't published works on it, so it can't be taken off now. */
    val inUse: Boolean,
)
