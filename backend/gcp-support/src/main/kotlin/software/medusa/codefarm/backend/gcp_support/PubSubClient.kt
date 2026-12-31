package software.medusa.codefarm.backend.gcp_support

import com.google.api.core.ApiService
import com.google.api.gax.batching.FlowControlSettings
import com.google.api.gax.core.CredentialsProvider
import com.google.api.gax.core.InstantiatingExecutorProvider
import com.google.api.gax.core.NoCredentialsProvider
import com.google.api.gax.grpc.InstantiatingGrpcChannelProvider
import com.google.api.gax.rpc.TransportChannelProvider
import com.google.cloud.pubsub.v1.MessageReceiver
import com.google.cloud.pubsub.v1.Publisher
import com.google.cloud.pubsub.v1.Subscriber
import com.google.common.util.concurrent.MoreExecutors
import com.google.protobuf.ByteString
import com.google.pubsub.v1.ProjectSubscriptionName
import com.google.pubsub.v1.PubsubMessage
import com.google.pubsub.v1.TopicName
import io.grpc.ManagedChannelBuilder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory

private const val publishTimeoutSeconds = 10L
private const val stopTimeoutSeconds = 5L

/** Pub/Sub didn't do what it was asked to. */
class PubSubException(message: String, cause: Throwable) : Exception(message, cause)

/**
 * The Pub/Sub topics and subscriptions of the project [projectId], as the process' own account.
 * Messages are text. With [emulatorAddress], like `localhost:8085`, they're an emulator's instead,
 * which has no accounts.
 */
class PubSubClient(
    private val projectId: String,
    private val emulatorAddress: String? = null,
    private val resubscriptionDelay: Duration = 10.seconds,
) : AutoCloseable {
  private val publishersByTopicName = ConcurrentHashMap<String, Publisher>()

  /** Returns once Pub/Sub has [message]; throws [PubSubException] if it doesn't take it. */
  fun publish(topicName: String, message: String) {
    val publisher = publishersByTopicName.computeIfAbsent(topicName, ::buildPublisher)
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

  /**
   * Hands the subscription's messages to [handle], one at a time, until the result is closed, which
   * cancels the [handle] that's running. A message is acknowledged once [handle] returns; if it
   * throws, Pub/Sub delivers it again.
   *
   * It never gives up. Google's library reconnects by itself while Pub/Sub is unreachable, but
   * stops for good at what it takes for a mistake, like a missing subscription or permission. As
   * those get fixed too, this logs the error and subscribes anew after [resubscriptionDelay].
   */
  fun subscribe(subscriptionName: String, handle: suspend (String) -> Unit): AutoCloseable {
    val subscribing =
        CoroutineScope(Dispatchers.IO).launch {
          while (true) {
            val failure = receiveUntilFailure(subscriptionName, handle)
            logger.error(
                "Stopped receiving from {}; subscribing again in {}",
                subscriptionName,
                resubscriptionDelay,
                failure,
            )
            delay(resubscriptionDelay)
          }
        }
    return AutoCloseable { runBlocking { subscribing.cancelAndJoin() } }
  }

  /** Receives messages until Google's library gives up, and gives the reason. */
  private suspend fun receiveUntilFailure(
      subscriptionName: String,
      handle: suspend (String) -> Unit,
  ): Throwable {
    val failure = CompletableDeferred<Throwable>()
    val handling = SupervisorJob()
    val subscriber =
        buildSubscriber(subscriptionName) { message, reply ->
          // If it throws, the subscriber refuses the message
          runBlocking(handling) { handle(message.data.toStringUtf8()) }
          reply.ack()
        }
    subscriber.addListener(
        object : ApiService.Listener() {
          override fun failed(from: ApiService.State, cause: Throwable) {
            failure.complete(cause)
          }
        },
        MoreExecutors.directExecutor(),
    )
    subscriber.startAsync()

    try {
      return failure.await()
    } finally {
      subscriber.stopAsync()
      handling.cancel()
      // One that failed has stopped already
      if (!failure.isCompleted) awaitStop(subscriber, subscriptionName)
    }
  }

  private fun awaitStop(subscriber: Subscriber, subscriptionName: String) {
    try {
      subscriber.awaitTerminated(stopTimeoutSeconds, TimeUnit.SECONDS)
    } catch (e: TimeoutException) {
      logger.warn("Receiving from {} didn't stop in time", subscriptionName, e)
    } catch (e: IllegalStateException) {
      logger.warn("Receiving from {} failed as it was stopped", subscriptionName, e)
    }
  }

  /** Stops publishing. Subscriptions are closed on their own. */
  override fun close() {
    publishersByTopicName.values.forEach { it.shutdown() }
    publishersByTopicName.values.forEach {
      it.awaitTermination(stopTimeoutSeconds, TimeUnit.SECONDS)
    }
  }

  private fun buildPublisher(topicName: String): Publisher {
    val builder = Publisher.newBuilder(TopicName.of(projectId, topicName))
    if (emulatorAddress != null) {
      builder
          .setCredentialsProvider(emulatorCredentialsProvider)
          .setChannelProvider(emulatorChannelProvider(emulatorAddress))
    }
    return builder.build()
  }

  private fun buildSubscriber(
      subscriptionName: String,
      messageReceiver: MessageReceiver,
  ): Subscriber {
    val builder =
        Subscriber.newBuilder(
                ProjectSubscriptionName.of(projectId, subscriptionName),
                messageReceiver,
            )
            // One message at a time, leaving the rest to other subscribers
            .setParallelPullCount(1)
            .setExecutorProvider(
                InstantiatingExecutorProvider.newBuilder().setExecutorThreadCount(1).build()
            )
            .setFlowControlSettings(
                FlowControlSettings.newBuilder().setMaxOutstandingElementCount(1L).build()
            )
    if (emulatorAddress != null) {
      builder
          .setCredentialsProvider(emulatorCredentialsProvider)
          .setChannelProvider(emulatorChannelProvider(emulatorAddress))
    }
    return builder.build()
  }

  private companion object {
    val logger = LoggerFactory.getLogger(PubSubClient::class.java)

    val emulatorCredentialsProvider: CredentialsProvider = NoCredentialsProvider.create()

    fun emulatorChannelProvider(emulatorAddress: String): TransportChannelProvider =
        InstantiatingGrpcChannelProvider.newBuilder()
            .setEndpoint(emulatorAddress)
            .setChannelConfigurator(ManagedChannelBuilder<*>::usePlaintext)
            .build()
  }
}
