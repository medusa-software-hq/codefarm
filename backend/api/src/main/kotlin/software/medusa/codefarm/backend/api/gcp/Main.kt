package software.medusa.codefarm.backend.api.gcp

import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.api.ApiStarter
import software.medusa.codefarm.backend.api.IapAuthenticationMode

/** The port the Deployment's container exposes, and its Service routes to, behind IAP. */
private const val port = 8080

private val logger = LoggerFactory.getLogger("software.medusa.codefarm.backend.api.gcp.Main")

/**
 * Answers the API in the cluster, behind the Gateway, telling users by IAP, whose tokens are for
 * the audience `CODEFARM_IAP_AUDIENCE`.
 */
fun main() {
  val iapAudience =
      checkNotNull(System.getenv("CODEFARM_IAP_AUDIENCE")?.takeIf { it.isNotBlank() }) {
        "CODEFARM_IAP_AUDIENCE isn't set."
      }

  ApiStarter.start(port, IapAuthenticationMode(iapAudience)).use {
    logger.info("Listening on port {}", it.port)
    Thread.currentThread().join()
  }
}
