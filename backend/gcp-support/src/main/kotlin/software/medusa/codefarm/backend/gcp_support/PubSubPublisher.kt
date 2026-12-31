package software.medusa.codefarm.backend.gcp_support

import com.google.cloud.pubsub.v1.Publisher
import com.google.protobuf.ByteString
import com.google.pubsub.v1.PubsubMessage
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

private const val publishTimeoutSeconds = 10L
private const val stopTimeoutSeconds = 5L

/** Pub/Sub didn't do what it was asked to. */
class PubSubException(message: String, cause: Throwable) : Exception(message, cause)

/** Publishes to one topic, over a connection of its own, so it's to be kept and closed. */
class PubSubPublisher
internal constructor(private val topicName: String, private val publisher: Publisher) :
    AutoCloseable {
  /** Returns once Pub/Sub has [message]; throws [PubSubException] if it doesn't take it. */
  fun publish(message: String) {
    val publishing =
        publisher.publish(
            PubsubMessage.newBuilder().setData(ByteString.copyFromUtf8(message)).build()
        )
    try {
      publishing.get(publishTimeoutSeconds, TimeUnit.SECONDS)
    } catch (e: ExecutionException) {
      throw PubSubException("Failed to publish to $topicName.", e.cause ?: e)
    } catch (e: TimeoutException) {
      throw PubSubException("Publishing to $topicName took too long.", e)
    }
  }

  override fun close() {
    publisher.shutdown()
    publisher.awaitTermination(stopTimeoutSeconds, TimeUnit.SECONDS)
  }
}
