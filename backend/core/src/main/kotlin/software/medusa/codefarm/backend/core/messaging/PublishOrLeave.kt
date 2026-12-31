package software.medusa.codefarm.backend.core.messaging

import org.slf4j.LoggerFactory

private val logger =
    LoggerFactory.getLogger("software.medusa.codefarm.backend.core.messaging.PublishOrLeave")

/** Publishes [job]; if that fails, leaves its work for the next reconciliation to find. */
fun MessagePublisher<Job>.publishOrLeave(job: Job) {
  try {
    publish(job)
  } catch (e: PublishingException) {
    logger.error("{} waits for the next reconciliation", job, e)
  }
}
