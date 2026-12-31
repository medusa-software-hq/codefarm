package software.medusa.codefarm.backend.api.gcp

import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.api.ApiStarter
import software.medusa.codefarm.backend.api.IapAuthenticationMode
import software.medusa.codefarm.backend.api.InquiryAsker
import software.medusa.codefarm.backend.core.gcp.PubSubJobPublisher
import software.medusa.codefarm.backend.core.gcp.productionDatabaseConnection
import software.medusa.codefarm.backend.core.inquiry.InquiryManager
import software.medusa.codefarm.backend.core.storage.openConnectionPool
import software.medusa.codefarm.backend.gcp_support.PubSubClient
import software.medusa.codefarm.backend.gcp_support.requiredEnvironmentVariable

/** The port the Deployment's container exposes, and its Service routes to, behind IAP. */
private const val port = 8080

private val logger = LoggerFactory.getLogger("software.medusa.codefarm.backend.api.gcp.Main")

/**
 * Answers the API in the cluster, behind the Gateway, telling users by IAP, whose tokens are for
 * the audience `CODEFARM_IAP_AUDIENCE`.
 */
fun main() {
  val authenticationMode =
      IapAuthenticationMode(requiredEnvironmentVariable("CODEFARM_IAP_AUDIENCE"))
  val pubSubClient = PubSubClient(requiredEnvironmentVariable("GOOGLE_CLOUD_PROJECT"))
  val inquiryManager = InquiryManager(openConnectionPool(productionDatabaseConnection()))
  val inquiryAsker = InquiryAsker(inquiryManager, PubSubJobPublisher(pubSubClient))

  ApiStarter.start(port, authenticationMode, inquiryManager, inquiryAsker).use {
    logger.info("Listening on port {}", it.port)
    Thread.currentThread().join()
  }
}
