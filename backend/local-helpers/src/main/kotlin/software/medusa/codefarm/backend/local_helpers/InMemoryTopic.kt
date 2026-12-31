package software.medusa.codefarm.backend.local_helpers

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import software.medusa.codefarm.backend.core.messaging.MessagePublisher
import software.medusa.codefarm.backend.core.messaging.MessageSubscription

private val redeliveryDelay = 1.seconds

/** A topic with a single subscription, for publishers and receivers in one process. */
class InMemoryTopic<MessageT> : MessagePublisher<MessageT>, MessageSubscription<MessageT> {
  private val channel = Channel<MessageT>(Channel.UNLIMITED)

  override fun publish(message: MessageT) {
    channel.trySend(message).getOrThrow()
  }

  override fun receive(handle: suspend (MessageT) -> Unit): AutoCloseable {
    val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    coroutineScope.launch {
      for (message in channel) {
        val delivery = coroutineScope.launch { handle(message) }
        delivery.join()
        if (delivery.isCancelled) {
          delay(redeliveryDelay)
          publish(message)
        }
      }
    }
    return AutoCloseable { runBlocking { coroutineScope.coroutineContext.job.cancelAndJoin() } }
  }
}
