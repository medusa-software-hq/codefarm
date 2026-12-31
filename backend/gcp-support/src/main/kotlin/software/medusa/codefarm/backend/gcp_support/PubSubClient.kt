package software.medusa.codefarm.backend.gcp_support

import com.google.api.gax.batching.FlowControlSettings
import com.google.api.gax.core.CredentialsProvider
import com.google.api.gax.core.InstantiatingExecutorProvider
import com.google.api.gax.core.NoCredentialsProvider
import com.google.api.gax.grpc.InstantiatingGrpcChannelProvider
import com.google.api.gax.rpc.TransportChannelProvider
import com.google.cloud.pubsub.v1.MessageReceiver
import com.google.cloud.pubsub.v1.Publisher
import com.google.cloud.pubsub.v1.Subscriber
import com.google.pubsub.v1.ProjectSubscriptionName
import com.google.pubsub.v1.TopicName
import io.grpc.ManagedChannelBuilder
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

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

  /** Gives access to the subscription's messages. */
  fun subscriber(subscriptionName: String): PubSubSubscriber =
      PubSubSubscriber(this, subscriptionName, resubscriptionDelay)

  /** Google's own subscriber, which works once: when it fails, it can't be started again. */
  internal fun buildSubscriber(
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
    val emulatorCredentialsProvider: CredentialsProvider = NoCredentialsProvider.create()

    fun emulatorChannelProvider(emulatorAddress: String): TransportChannelProvider =
        InstantiatingGrpcChannelProvider.newBuilder()
            .setEndpoint(emulatorAddress)
            .setChannelConfigurator(ManagedChannelBuilder<*>::usePlaintext)
            .build()
  }
}
