package software.medusa.codefarm.backend.core

import java.util.UUID
import kotlinx.serialization.Serializable

// IDs are opaque strings to the API's clients, and UUIDs in the database

/** A person who uses Codefarm, and owns cycles and API keys. */
@Serializable
@JvmInline
value class PersonId(@Serializable(with = UuidSerializer::class) val value: UUID)

/** One of a person's cycles. */
@Serializable
@JvmInline
value class CycleId(@Serializable(with = UuidSerializer::class) val value: UUID)

/** A task, in a cycle. */
@Serializable
@JvmInline
value class TaskId(@Serializable(with = UuidSerializer::class) val value: UUID)

/** A repository on Codefarm's global list. */
@Serializable
@JvmInline
value class RepositoryId(@Serializable(with = UuidSerializer::class) val value: UUID)

/** One try at a task. */
@Serializable
@JvmInline
value class TaskAttemptId(@Serializable(with = UuidSerializer::class) val value: UUID)

/** An AI review round of an attempt. */
@Serializable
@JvmInline
value class AiReviewRoundId(@Serializable(with = UuidSerializer::class) val value: UUID)

/** A person's review of an attempt. */
@Serializable
@JvmInline
value class HumanReviewId(@Serializable(with = UuidSerializer::class) val value: UUID)

/** A question a person asks about an attempt, during human review. */
@Serializable
@JvmInline
value class InquiryId(@Serializable(with = UuidSerializer::class) val value: UUID)

/** A row of the jobs table. */
@Serializable
@JvmInline
value class JobId(@Serializable(with = UuidSerializer::class) val value: UUID)

/** An API key, by its row; never the key itself. */
@Serializable
@JvmInline
value class ApiKeyId(@Serializable(with = UuidSerializer::class) val value: UUID)

/**
 * A run: one bounded loop of model calls and tool calls. Its kind says which agent produced it, as
 * both share the `runs` table.
 */
sealed interface RunId {
  val value: UUID
}

/** A run of the implementer: an attempt's or an inquiry's. */
@Serializable
@JvmInline
value class TaskRunId(@Serializable(with = UuidSerializer::class) override val value: UUID) : RunId

/** A run of the AI reviewer. */
@Serializable
@JvmInline
value class AiReviewRunId(@Serializable(with = UuidSerializer::class) override val value: UUID) :
    RunId
