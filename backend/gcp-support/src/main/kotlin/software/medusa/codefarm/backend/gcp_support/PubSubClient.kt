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
import com.google.pubsub.v1.ProjectSubscriptionName
import com.google.pubsub.v1.TopicName
import io.grpc.ManagedChannelBuilder
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import org.slf4j.LoggerFactory

private const val stopTimeoutSeconds = 5L

/**
 * The Pub/Sub topics and subscriptions of the project [projectId], as the process' own account.
 * Messages are text. With [emulatorAddress], like `localhost:8085`, they're an emulator's instead,
 * which has no accounts.
 */
class PubSubClient(
    private val projectId: String,
    private val emulatorAddress: String? = null,
    private val resubscriptionDelay: Duration = 10.seconds,
) {
  /** Opens the topic for publishing, until the result is closed. */
  fun openPublisher(topicName: String): PubSubPublisher {
    val builder = Publisher.newBuilder(TopicName.of(projectId, topicName))
    if (emulatorAddress != null) {
      builder
          .setCredentialsProvider(emulatorCredentialsProvider)
          .setChannelProvider(emulatorChannelProvider(emulatorAddress))
    }
    return PubSubPublisher(topicName, builder.build())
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
    val handling = SupervisorJob()
    val subscriber =
        buildSubscriber(subscriptionName) { message, reply ->
          // If it throws, the subscriber refuses the message
          runBlocking(handling) { handle(message.data.toStringUtf8()) }
          reply.ack()
        }
    try {
      return subscriber.startAndAwaitFailure()
    } finally {
      subscriber.stopAsync()
      handling.cancel()
      awaitStop(subscriber, subscriptionName)
    }
  }

  /** The listener comes first, as it isn't told of a failure from before it was added. */
  private suspend fun Subscriber.startAndAwaitFailure(): Throwable =
      suspendCancellableCoroutine { continuation ->
        addListener(
            object : ApiService.Listener() {
              override fun failed(from: ApiService.State, failure: Throwable) =
                  continuation.resume(failure)
            },
            MoreExecutors.directExecutor(),
        )
        startAsync()
      }

  private fun awaitStop(subscriber: Subscriber, subscriptionName: String) {
    try {
      subscriber.awaitTerminated(stopTimeoutSeconds, TimeUnit.SECONDS)
    } catch (e: TimeoutException) {
      logger.warn("Receiving from {} didn't stop in time", subscriptionName, e)
    } catch (_: IllegalStateException) {
      // It failed, so it's stopped too
    }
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
