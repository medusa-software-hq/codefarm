package software.medusa.codefarm.backend.worker.gcp

import kotlin.system.exitProcess
import software.medusa.codefarm.backend.core.gcp.PubSubJobPublisher
import software.medusa.codefarm.backend.core.gcp.PubSubJobSubscription
import software.medusa.codefarm.backend.core.gcp.PubSubReconciliationSubscription
import software.medusa.codefarm.backend.core.gcp.productionDatabaseConnection
import software.medusa.codefarm.backend.core.inquiry.InquiryService
import software.medusa.codefarm.backend.core.storage.openConnectionPool
import software.medusa.codefarm.backend.gcp_support.PubSubClient
import software.medusa.codefarm.backend.gcp_support.requiredEnvironmentVariable
import software.medusa.codefarm.backend.worker.FakeLanguageModel
import software.medusa.codefarm.backend.worker.Worker

/**
 * Works in the cluster until the process is asked to stop, on the jobs that Pub/Sub brings. If they
 * stop coming, it exits, for Kubernetes to start it again.
 */
fun main() {
  val pubSubClient = PubSubClient(requiredEnvironmentVariable("GOOGLE_CLOUD_PROJECT"))
  val inquiryService =
      InquiryService(
          openConnectionPool(productionDatabaseConnection()),
          PubSubJobPublisher(pubSubClient),
      )
  val worker =
      Worker(
          inquiryService,
          FakeLanguageModel,
          PubSubJobSubscription(pubSubClient, onFailure = { exitProcess(1) }),
          PubSubReconciliationSubscription(pubSubClient, onFailure = { exitProcess(1) }),
      )

  val runningWorker = worker.start()
  Runtime.getRuntime()
      .addShutdownHook(
          Thread {
            // Giving work back publishes jobs
            runningWorker.close()
            pubSubClient.close()
          }
      )
  Thread.currentThread().join()
}
