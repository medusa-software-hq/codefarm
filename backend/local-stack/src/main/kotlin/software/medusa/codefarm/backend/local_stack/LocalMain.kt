package software.medusa.codefarm.backend.local_stack

import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.api.ApiStarter
import software.medusa.codefarm.backend.api.FixedAuthenticationMode
import software.medusa.codefarm.backend.api.InquiryAsker
import software.medusa.codefarm.backend.core.inquiry.InquiryManager
import software.medusa.codefarm.backend.core.messaging.Job
import software.medusa.codefarm.backend.local_helpers.InMemoryTopic
import software.medusa.codefarm.backend.local_helpers.LocalPostgres
import software.medusa.codefarm.backend.worker.FakeLanguageModel
import software.medusa.codefarm.backend.worker.Worker

private const val port = 8080

private val logger = LoggerFactory.getLogger("software.medusa.codefarm.backend.local_stack.Main")

/**
 * Codefarm on a developer's machine, the API and the worker in one process, messaging in memory and
 * over a PostgreSQL that starts empty each time, with `CODEFARM_LOCAL_USER_EMAIL` (or
 * `dev@localhost`) as the one user, as there is no IAP.
 */
fun main() {
  val userEmail =
      System.getenv("CODEFARM_LOCAL_USER_EMAIL")?.takeIf { it.isNotBlank() } ?: "dev@localhost"

  val jobTopic = InMemoryTopic<Job>()
  val inquiryManager = InquiryManager(LocalPostgres.createDatabase())
  val inquiryAsker = InquiryAsker(inquiryManager, jobTopic)

  // Nothing requests reconciliations here, as no jobs get lost; the worker still makes its first
  val worker = Worker(inquiryManager, FakeLanguageModel, jobTopic, jobTopic, InMemoryTopic())
  Runtime.getRuntime().addShutdownHook(Thread(worker.start()::close))

  ApiStarter.start(port, FixedAuthenticationMode(userEmail), inquiryManager, inquiryAsker).use {
    logger.info("Listening on port {}", it.port)
    Thread.currentThread().join()
  }
}
