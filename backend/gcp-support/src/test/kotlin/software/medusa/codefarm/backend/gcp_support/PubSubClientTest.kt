package software.medusa.codefarm.backend.gcp_support

import com.google.protobuf.ByteString
import com.google.protobuf.Empty
import com.google.pubsub.v1.AcknowledgeRequest
import com.google.pubsub.v1.ModifyAckDeadlineRequest
import com.google.pubsub.v1.PublishRequest
import com.google.pubsub.v1.PublishResponse
import com.google.pubsub.v1.PublisherGrpc
import com.google.pubsub.v1.PubsubMessage
import com.google.pubsub.v1.ReceivedMessage
import com.google.pubsub.v1.StreamingPullRequest
import com.google.pubsub.v1.StreamingPullResponse
import com.google.pubsub.v1.SubscriberGrpc
import io.grpc.Server
import io.grpc.ServerBuilder
import io.grpc.Status
import io.grpc.stub.StreamObserver
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.awaitCancellation

private const val timeoutSeconds = 10L

/** The least of Pub/Sub that shows how the client uses it: one topic, with one subscription. */
private class FakePubSub {
  /** How many more times it refuses to let anyone subscribe. */
  val refusalCount = AtomicInteger()

  val acknowledgedMessages = LinkedBlockingQueue<String>()

  /** By their acknowledgement IDs, which are their indexes. */
  private val sentMessages = CopyOnWriteArrayList<String>()

  private val stream = CompletableFuture<StreamObserver<StreamingPullResponse>>()

  @Synchronized
  private fun deliver(message: String) {
    sentMessages += message
    val receivedMessage =
        ReceivedMessage.newBuilder()
            .setAckId("${sentMessages.lastIndex}")
            .setMessage(PubsubMessage.newBuilder().setData(message.toByteStringUtf8()))
    stream
        .get(timeoutSeconds, TimeUnit.SECONDS)
        .onNext(StreamingPullResponse.newBuilder().addReceivedMessages(receivedMessage).build())
  }

  val publisherService =
      object : PublisherGrpc.PublisherImplBase() {
        override fun publish(request: PublishRequest, response: StreamObserver<PublishResponse>) {
          if (!request.topic.endsWith("/topics/topic")) {
            response.onError(Status.NOT_FOUND.asRuntimeException())
            return
          }
          request.messagesList.forEach { deliver(it.data.toStringUtf8()) }
          val messageIds = request.messagesList.indices.map { "$it" }
          response.answer(PublishResponse.newBuilder().addAllMessageIds(messageIds).build())
        }
      }

  val subscriberService =
      object : SubscriberGrpc.SubscriberImplBase() {
        override fun streamingPull(
            response: StreamObserver<StreamingPullResponse>
        ): StreamObserver<StreamingPullRequest> =
            object : StreamObserver<StreamingPullRequest> {
              override fun onNext(request: StreamingPullRequest) {
                if (request.subscription.isEmpty()) return
                if (refusalCount.getAndDecrement() > 0) {
                  response.onError(Status.PERMISSION_DENIED.asRuntimeException())
                } else {
                  stream.complete(response)
                }
              }

              override fun onError(error: Throwable) = Unit

              override fun onCompleted() = response.onCompleted()
            }

        override fun acknowledge(request: AcknowledgeRequest, response: StreamObserver<Empty>) {
          request.ackIdsList.forEach { acknowledgedMessages += sentMessages[it.toInt()] }
          response.answer(Empty.getDefaultInstance())
        }

        // A deadline of zero refuses the message
        override fun modifyAckDeadline(
            request: ModifyAckDeadlineRequest,
            response: StreamObserver<Empty>,
        ) {
          response.answer(Empty.getDefaultInstance())
          if (request.ackDeadlineSeconds == 0) {
            request.ackIdsList.forEach { deliver(sentMessages[it.toInt()]) }
          }
        }
      }

  private fun <Response> StreamObserver<Response>.answer(response: Response) {
    onNext(response)
    onCompleted()
  }

  private fun String.toByteStringUtf8() = ByteString.copyFromUtf8(this)
}

class PubSubClientTest {
  private val fakePubSub = FakePubSub()

  private val server: Server =
      ServerBuilder.forPort(0)
          .addService(fakePubSub.publisherService)
          .addService(fakePubSub.subscriberService)
          .build()
          .start()

  private val pubSubClient =
      PubSubClient("project", "localhost:${server.port}", resubscriptionDelay = 100.milliseconds)

  private val publisher = pubSubClient.openPublisher("topic")

  @AfterTest
  fun stop() {
    publisher.close()
    server.shutdownNow()
  }

  private fun <Element> LinkedBlockingQueue<Element>.await(): Element? =
      poll(timeoutSeconds, TimeUnit.SECONDS)

  @Test
  fun `acknowledges messages once they're handled`() {
    val handledMessages = LinkedBlockingQueue<String>()
    pubSubClient
        .subscribe("subscription") { handledMessages += it }
        .use {
          publisher.publish("Hello")
          assertEquals("Hello", handledMessages.await())
          assertEquals("Hello", fakePubSub.acknowledgedMessages.await())
        }
  }

  @Test
  fun `gets a message again if handling it failed`() {
    val handledMessages = LinkedBlockingQueue<String>()
    pubSubClient
        .subscribe("subscription") { message ->
          handledMessages += message
          check(handledMessages.size > 1) { "Fails at first" }
        }
        .use {
          publisher.publish("Hello")
          assertEquals("Hello", fakePubSub.acknowledgedMessages.await())
          assertEquals(listOf("Hello", "Hello"), handledMessages.toList())
        }
  }

  @Test
  fun `cancels handling when it's closed, without acknowledging`() {
    val handledMessages = LinkedBlockingQueue<String>()
    val subscription =
        pubSubClient.subscribe("subscription") { message ->
          handledMessages += message
          awaitCancellation()
        }
    publisher.publish("Hello")
    assertEquals("Hello", handledMessages.await())

    subscription.close()
    assertNull(fakePubSub.acknowledgedMessages.poll())
  }

  @Test
  fun `keeps subscribing until it's let to`() {
    fakePubSub.refusalCount.set(3)
    pubSubClient
        .subscribe("subscription") {}
        .use {
          publisher.publish("Hello")
          assertEquals("Hello", fakePubSub.acknowledgedMessages.await())
        }
  }

  @Test
  fun `tells when it can't publish`() {
    pubSubClient.openPublisher("missing").use { publisher ->
      assertFailsWith<PubSubException> { publisher.publish("Hello") }
    }
  }
}
