package software.medusa.codefarm.backend.gcp_support

import com.google.api.core.ApiService
import com.google.cloud.pubsub.v1.Subscriber
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.coroutines.resume
import kotlin.time.Duration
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
 * Receives one subscription's messages. It holds nothing until [receive] is called, so there's
 * nothing else to close.
 */
class PubSubSubscriber
internal constructor(
    private val pubSubClient: PubSubClient,
    private val subscriptionName: String,
    private val resubscriptionDelay: Duration,
) {
  /**
   * Hands the subscription's messages to [handle], one at a time, until the result is closed, which
   * cancels the [handle] that's running. A message is acknowledged once [handle] returns; if it
   * throws, Pub/Sub delivers it again.
   *
   * It never gives up. Google's library reconnects by itself while Pub/Sub is unreachable, but
   * stops for good at what it takes for a mistake, like a missing subscription or permission. As
   * those get fixed too, this logs the error and subscribes anew after [resubscriptionDelay].
   */
  fun receive(handle: suspend (String) -> Unit): AutoCloseable {
    val subscribing =
        CoroutineScope(Dispatchers.IO).launch {
          while (true) {
            val failure = receiveUntilFailure(handle)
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
  private suspend fun receiveUntilFailure(handle: suspend (String) -> Unit): Throwable {
    val handling = SupervisorJob()
    val subscriber =
        pubSubClient.buildSubscriber(subscriptionName) { message, reply ->
          // If it throws, the subscriber refuses the message
          runBlocking(handling) { handle(message.data.toStringUtf8()) }
          reply.ack()
        }
    try {
      return subscriber.startAndAwaitFailure()
    } finally {
      subscriber.stopAsync()
      handling.cancel()
      awaitStop(subscriber)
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

  private fun awaitStop(subscriber: Subscriber) {
    try {
      subscriber.awaitTerminated(stopTimeoutSeconds, TimeUnit.SECONDS)
    } catch (e: TimeoutException) {
      logger.warn("Receiving from {} didn't stop in time", subscriptionName, e)
    } catch (_: IllegalStateException) {
      // It failed, so it's stopped too
    }
  }

  private companion object {
    val logger = LoggerFactory.getLogger(PubSubSubscriber::class.java)
  }
}
