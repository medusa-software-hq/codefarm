package software.medusa.codefarm.backend.core.messaging

/** Sends messages to whoever subscribes to them. */
fun interface MessagePublisher<Message> {
  /** Returns once [message] is sure to be delivered; throws [PublishingException] if it isn't. */
  fun publish(message: Message)
}

class PublishingException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Messages waiting to be received, which all of its receivers share: each goes to one of them. */
interface MessageSubscription<Message> {
  /**
   * Hands messages to [handle], one at a time, until the result is closed, which cancels the
   * [handle] that's running. A message is done with once [handle] returns; if it throws, the
   * message is delivered again.
   */
  fun receive(handle: suspend (Message) -> Unit): AutoCloseable
}
