package software.medusa.codefarm.backend.main

import software.medusa.codefarm.backend.api.ApiStarter

/** The port the Deployment's container exposes, and its Service routes to, behind IAP. */
private const val port = 8080

/** The service in the cluster, behind the Gateway. */
fun main() {
  ApiStarter.start(port = port).use { Thread.currentThread().join() }
}
