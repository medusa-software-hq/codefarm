package software.medusa.codefarm.backend.worker.gcp

import software.medusa.codefarm.backend.core.gcp.jobSubscription
import software.medusa.codefarm.backend.core.gcp.openJobPublisher
import software.medusa.codefarm.backend.core.gcp.productionDatabaseConnection
import software.medusa.codefarm.backend.core.gcp.reconciliationSubscription
import software.medusa.codefarm.backend.core.inquiry.InquiryManager
import software.medusa.codefarm.backend.core.storage.openConnectionPool
import software.medusa.codefarm.backend.gcp_support.PubSubClient
import software.medusa.codefarm.backend.gcp_support.requiredEnvironmentVariable
import software.medusa.codefarm.backend.worker.FakeLanguageModel
import software.medusa.codefarm.backend.worker.Worker

/** Works in the cluster until the process is asked to stop, on the jobs that Pub/Sub brings. */
fun main() {
  val pubSubClient = PubSubClient(requiredEnvironmentVariable("GOOGLE_CLOUD_PROJECT"))
  val jobPublisher = pubSubClient.openJobPublisher()
  val inquiryManager = InquiryManager(openConnectionPool(productionDatabaseConnection()))
  val worker =
      Worker(
          inquiryManager,
          FakeLanguageModel,
          jobPublisher,
          pubSubClient.jobSubscription(),
          pubSubClient.reconciliationSubscription(),
      )

  val runningWorker = worker.start()
  Runtime.getRuntime()
      .addShutdownHook(
          Thread {
            // Giving work back publishes jobs
            runningWorker.close()
            jobPublisher.close()
          }
      )
  Thread.currentThread().join()
}
