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

/** Publishes jobs to Pub/Sub. */
class PubSubJobPublisher(private val pubSubClient: PubSubClient) : MessagePublisher<Job> {
  override fun publish(message: Job) {
    try {
      pubSubClient.publish(jobTopicName, encodeJob(message))
    } catch (e: PubSubException) {
      throw PublishingException("Failed to publish $message.", e)
    }
  }
}

/** The jobs from Pub/Sub, for all workers to share; [onFailure] is called if they stop coming. */
class PubSubJobSubscription(
    private val pubSubClient: PubSubClient,
    private val onFailure: (Throwable) -> Unit,
) : MessageSubscription<Job> {
  override fun receive(handle: suspend (Job) -> Unit): AutoCloseable =
      pubSubClient.subscribe(jobSubscriptionName, onFailure) { message ->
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
 * The requests to reconcile from Pub/Sub, whatever their messages say, for all workers to share;
 * [onFailure] is called if they stop coming.
 */
class PubSubReconciliationSubscription(
    private val pubSubClient: PubSubClient,
    private val onFailure: (Throwable) -> Unit,
) : MessageSubscription<ReconciliationRequest> {
  override fun receive(handle: suspend (ReconciliationRequest) -> Unit): AutoCloseable =
      pubSubClient.subscribe(reconciliationSubscriptionName, onFailure) {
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
