package software.medusa.codefarm.backend.api.gcp

import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.api.ApiStarter
import software.medusa.codefarm.backend.api.iapCallerSource

/** The port the Deployment's container exposes, and its Service routes to, behind IAP. */
private const val port = 8080

private val logger = LoggerFactory.getLogger("software.medusa.codefarm.backend.api.gcp.Main")

/** Answers the API in the cluster, behind the Gateway, telling callers by IAP. */
fun main() {
  ApiStarter.start(port, iapCallerSource).use {
    logger.info("Listening on port {}", it.port)
    Thread.currentThread().join()
  }
}
