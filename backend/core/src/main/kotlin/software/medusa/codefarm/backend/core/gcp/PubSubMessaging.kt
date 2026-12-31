package software.medusa.codefarm.backend.core.gcp

import kotlinx.serialization.KSerializer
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

private val logger =
    LoggerFactory.getLogger("software.medusa.codefarm.backend.core.gcp.PubSubMessaging")

/** Opens the jobs' topic for publishing. */
fun PubSubClient.openJobPublisher(): MessagePublisher<Job> =
    openMessagePublisher(jobTopicName, Job.serializer())

/** The jobs, for all workers to share. */
fun PubSubClient.jobSubscription(): MessageSubscription<Job> =
    messageSubscription(jobSubscriptionName, Job.serializer())

/** The requests to reconcile, whatever their messages say, for all workers to share. */
fun PubSubClient.reconciliationSubscription(): MessageSubscription<ReconciliationRequest> {
  val pubSubSubscriber = subscriber(reconciliationSubscriptionName)
  return object : MessageSubscription<ReconciliationRequest> {
    override fun receive(handle: suspend (ReconciliationRequest) -> Unit) =
        pubSubSubscriber.receive {
          handle(ReconciliationRequest)
        }
  }
}

/** Opens a topic for publishing messages in JSON, as [messageSerializer] writes them. */
private fun <MessageT : Any> PubSubClient.openMessagePublisher(
    topicName: String,
    messageSerializer: KSerializer<MessageT>,
): MessagePublisher<MessageT> {
  val pubSubPublisher = openPublisher(topicName)
  return object : MessagePublisher<MessageT> {
    override fun publish(message: MessageT) {
      try {
        pubSubPublisher.publish(Json.encodeToString(messageSerializer, message))
      } catch (e: PubSubException) {
        throw PublishingException("Failed to publish $message.", e)
      }
    }

    override fun close() = pubSubPublisher.close()
  }
}

/** A subscription to messages in JSON, as [messageSerializer] reads them. */
private fun <MessageT : Any> PubSubClient.messageSubscription(
    subscriptionName: String,
    messageSerializer: KSerializer<MessageT>,
): MessageSubscription<MessageT> {
  val pubSubSubscriber = subscriber(subscriptionName)
  return object : MessageSubscription<MessageT> {
    override fun receive(handle: suspend (MessageT) -> Unit) = pubSubSubscriber.receive { text ->
      val message = decodeMessage(text, messageSerializer)
      if (message != null) {
        handle(message)
      } else {
        // Getting it again wouldn't help. If it's from a newer version, a reconciliation will
        logger.error("Dropped an unknown message from {}: {}", subscriptionName, text)
      }
    }
  }
}

/** The message in [text]; null if there's none this version knows. */
internal fun <MessageT : Any> decodeMessage(
    text: String,
    messageSerializer: KSerializer<MessageT>,
): MessageT? =
    try {
      Json.decodeFromString(messageSerializer, text)
    } catch (_: IllegalArgumentException) {
      // Not JSON, or not such a message (a SerializationException is one too), or not a valid id
      null
    }
