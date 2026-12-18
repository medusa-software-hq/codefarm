package software.medusa.codefarm.backend.gcp_support

import com.google.api.core.ApiService
import com.google.cloud.pubsub.v1.AckReplyConsumer
import com.google.cloud.pubsub.v1.Publisher
import com.google.cloud.pubsub.v1.Subscriber
import com.google.cloud.pubsub.v1.SubscriptionAdminClient
import com.google.common.util.concurrent.MoreExecutors
import com.google.protobuf.ByteString
import com.google.protobuf.Duration
import com.google.pubsub.v1.ExpirationPolicy
import com.google.pubsub.v1.ProjectSubscriptionName
import com.google.pubsub.v1.PubsubMessage
import com.google.pubsub.v1.Subscription
import com.google.pubsub.v1.TopicName
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.channel.ChangeHerald
import software.medusa.codefarm.backend.channel.ChangeLookout
import software.medusa.codefarm.backend.channel.InMemoryChannel
import software.medusa.codefarm.backend.channel.InMemoryJobBell
import software.medusa.codefarm.backend.channel.JobBell
import software.medusa.codefarm.backend.core.AiReviewRunId
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.RunId
import software.medusa.codefarm.backend.core.TaskRunId

/** What a process hears through Pub/Sub. */
enum class Hearing {
  /** Changes only: the primary pods, whose readers watch them. */
  Changes,

  /** Changes and new jobs: the worker, which also waits for CI. */
  ChangesAndJobs,
}

/**
 * The herald, the lookout and the bell across processes, through Pub/Sub's topics `changes` and
 * `jobs` in [projectId]: what any process announces, every process hears, the one that announced it
 * included. Neither touches the database, so it can sleep while nothing happens.
 *
 * Each process hears `changes` through a subscription of its own, named after [processName], which
 * it makes on starting and deletes on closing; one it leaves behind expires after a day unused. The
 * worker hears `jobs` through the subscription `jobs-worker`, where a ring waits while no worker
 * runs. What it hears goes to this process' [InMemoryChannel] and [InMemoryJobBell]. Signals may be
 * lost, so on each start every watcher reads again and the bell rings: Postgres stays the source of
 * truth.
 */
class PubSubChannel(
    private val projectId: String,
    processName: String,
    hearing: Hearing,
) : ChangeHerald, ChangeLookout, JobBell, AutoCloseable {
  private val local = InMemoryChannel()
  private val bell = InMemoryJobBell()

  private val changesPublisher = Publisher.newBuilder(TopicName.of(projectId, changesTopic)).build()
  private val jobsPublisher = Publisher.newBuilder(TopicName.of(projectId, jobsTopic)).build()

  private val changesSubscription =
      ProjectSubscriptionName.of(projectId, "$changesTopic-${subscriptionSafe(processName)}")

  private val subscribers: List<Subscriber>

  init {
    makeChangesSubscription()
    subscribers = buildList {
      add(subscribe(changesSubscription, local::hear))
      if (hearing == Hearing.ChangesAndJobs) {
        add(subscribe(ProjectSubscriptionName.of(projectId, jobsSubscription)) { bell.ring() })
      }
    }
    subscribers.forEach { it.startAsync().awaitRunning(startTimeoutSeconds, TimeUnit.SECONDS) }
    logger.info(
        "Listening for changes{}",
        if (hearing == Hearing.ChangesAndJobs) " and jobs" else "",
    )
    // What was announced before this process listened is lost: read everything again
    local.announceEverything()
    bell.ring()
  }

  override fun announceCycleChange(id: CycleId) = publish(changesPublisher, "cycle:${id.value}")

  override fun announceRunChange(id: RunId) =
      publish(
          changesPublisher,
          when (id) {
            is TaskRunId -> "task-run:${id.value}"
            is AiReviewRunId -> "review-run:${id.value}"
          },
      )

  override fun announceCiChange(commit: CommitHash) =
      publish(changesPublisher, "ci:${commit.value}")

  override fun watchCycle(id: CycleId): Flow<Unit> = local.watchCycle(id)

  override fun watchRun(id: RunId): Flow<Unit> = local.watchRun(id)

  override fun watchCi(commit: CommitHash): Flow<Unit> = local.watchCi(commit)

  override fun ring() = publish(jobsPublisher, "")

  override suspend fun awaitRing(until: Instant?) = bell.awaitRing(until)

  override fun close() {
    subscribers.forEach { it.stopAsync() }
    subscribers.forEach {
      runCatching { it.awaitTerminated(closeTimeoutSeconds, TimeUnit.SECONDS) }
    }
    for (publisher in listOf(changesPublisher, jobsPublisher)) {
      publisher.shutdown()
      publisher.awaitTermination(closeTimeoutSeconds, TimeUnit.SECONDS)
    }
    try {
      SubscriptionAdminClient.create().use { it.deleteSubscription(changesSubscription.toString()) }
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
      logger.warn("Failed to delete {}; it expires unused", changesSubscription, e)
    }
  }

  /**
   * Sends [payload] without waiting; a signal that can't be sent is lost, like any signal may be.
   */
  private fun publish(publisher: Publisher, payload: String) {
    publisher.publish(PubsubMessage.newBuilder().setData(ByteString.copyFromUtf8(payload)).build())
  }

  private fun makeChangesSubscription() {
    SubscriptionAdminClient.create().use { admin ->
      admin.createSubscription(
          Subscription.newBuilder()
              .setName(changesSubscription.toString())
              .setTopic(TopicName.of(projectId, changesTopic).toString())
              .setAckDeadlineSeconds(ackDeadlineSeconds)
              // A signal is worth nothing later: one nobody heard soon is dropped
              .setMessageRetentionDuration(seconds(retentionSeconds))
              .setExpirationPolicy(ExpirationPolicy.newBuilder().setTtl(seconds(expirySeconds)))
              .build()
      )
    }
  }

  private companion object {
    const val changesTopic = "changes"
    const val jobsTopic = "jobs"
    const val jobsSubscription = "jobs-worker"
    const val ackDeadlineSeconds = 10
    const val retentionSeconds = 600L
    // Pub/Sub's shortest expiry
    const val expirySeconds = 86_400L
    const val startTimeoutSeconds = 30L
    const val closeTimeoutSeconds = 5L

    fun seconds(value: Long): Duration = Duration.newBuilder().setSeconds(value).build()

    /** A subscription name's part: lowercase letters, digits and dashes. */
    fun subscriptionSafe(name: String) = name.lowercase().replace(Regex("[^a-z0-9-]"), "-")
  }
}

private val logger = LoggerFactory.getLogger(PubSubChannel::class.java)

/** A subscriber that hands each message's text to [hear] and acknowledges it. */
private fun subscribe(name: ProjectSubscriptionName, hear: (String) -> Unit): Subscriber {
  val subscriber =
      Subscriber.newBuilder(name) { message: PubsubMessage, reply: AckReplyConsumer ->
            hear(message.data.toStringUtf8())
            reply.ack()
          }
          .build()
  // The client retries what it can; a subscriber that still fails leaves readers to their own
  // reconnecting, and the worker to the jobs' due times, so it says so
  subscriber.addListener(
      object : ApiService.Listener() {
        override fun failed(from: ApiService.State, failure: Throwable) {
          logger.error("Stopped hearing {}", name, failure)
        }
      },
      MoreExecutors.directExecutor(),
  )
  return subscriber
}

/**
 * Passes on a change another process announced, as [PubSubChannel.announceCycleChange] etc. wrote
 * it.
 */
private fun InMemoryChannel.hear(change: String) {
  val (kind, value) = change.split(':', limit = 2).let { it[0] to it.getOrNull(1).orEmpty() }
  try {
    when (kind) {
      "cycle" -> announceCycleChange(CycleId(UUID.fromString(value)))
      "task-run" -> announceRunChange(TaskRunId(UUID.fromString(value)))
      "review-run" -> announceRunChange(AiReviewRunId(UUID.fromString(value)))
      "ci" -> announceCiChange(CommitHash(value))
      else -> logger.warn("Ignored an unknown change: {}", change)
    }
  } catch (e: IllegalArgumentException) {
    logger.warn("Ignored a malformed change: {}", change, e)
  }
}
