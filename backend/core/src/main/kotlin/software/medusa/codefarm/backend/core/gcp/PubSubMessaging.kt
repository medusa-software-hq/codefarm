package software.medusa.codefarm.backend.core.gcp

import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.core.messaging.Job
import software.medusa.codefarm.backend.core.messaging.MessagePublisher
import software.medusa.codefarm.backend.core.messaging.MessageSubscription
import software.medusa.codefarm.backend.core.messaging.PublishingException
import software.medusa.codefarm.backend.core.messaging.ReconciliationRequest
import software.medusa.codefarm.backend.gcp_support.PubSubClient
import software.medusa.codefarm.backend.gcp_support.PubSubException

// The topics and subscriptions that codefarm-gen3-infra declares. Cloud Scheduler publishes to the
// topic of worker-reconcile

private const val jobTopicName = "jobs"
private const val jobSubscriptionName = "worker-jobs"
private const val reconciliationSubscriptionName = "worker-reconcile"

/** Publishes jobs to Pub/Sub, until it's closed. */
class PubSubJobPublisher(pubSubClient: PubSubClient) : MessagePublisher<Job>, AutoCloseable {
  private val pubSubPublisher = pubSubClient.openPublisher(jobTopicName)

  override fun publish(message: Job) {
    try {
      pubSubPublisher.publish(encodeJob(message))
    } catch (e: PubSubException) {
      throw PublishingException("Failed to publish $message.", e)
    }
  }

  override fun close() = pubSubPublisher.close()
}

/** The jobs from Pub/Sub, for all workers to share. */
class PubSubJobSubscription(pubSubClient: PubSubClient) : MessageSubscription<Job> {
  private val pubSubSubscriber = pubSubClient.subscriber(jobSubscriptionName)

  override fun receive(handle: suspend (Job) -> Unit): AutoCloseable =
      pubSubSubscriber.receive { message ->
        val job = decodeJob(message)
        if (job != null) {
          handle(job)
        } else {
          // Getting it again wouldn't help. If it's from a newer version, a reconciliation will
          logger.error("Dropped a job that isn't one: {}", message)
        }
      }

  private companion object {
    val logger = LoggerFactory.getLogger(PubSubJobSubscription::class.java)
  }
}

/**
 * The requests to reconcile from Pub/Sub, whatever their messages say, for all workers to share.
 */
class PubSubReconciliationSubscription(pubSubClient: PubSubClient) :
    MessageSubscription<ReconciliationRequest> {
  private val pubSubSubscriber = pubSubClient.subscriber(reconciliationSubscriptionName)

  override fun receive(handle: suspend (ReconciliationRequest) -> Unit): AutoCloseable =
      pubSubSubscriber.receive {
        handle(ReconciliationRequest)
      }
}

internal fun encodeJob(job: Job): String = Json.encodeToString<Job>(job)

/** The job in [message]; null if there's none this version knows. */
internal fun decodeJob(message: String): Job? =
    try {
      Json.decodeFromString<Job>(message)
    } catch (_: IllegalArgumentException) {
      // Not JSON, or not a job's (a SerializationException is one too), or not a valid id
      null
    }
