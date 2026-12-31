package software.medusa.codefarm.backend.local_stack

import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.api.ApiStarter
import software.medusa.codefarm.backend.api.FixedAuthenticationMode

private const val port = 8080

private val logger = LoggerFactory.getLogger("software.medusa.codefarm.backend.local_stack.Main")

/**
 * Codefarm on a developer's machine, with `CODEFARM_LOCAL_USER_EMAIL` (or `dev@localhost`) as the
 * one user, as there is no IAP.
 */
fun main() {
  val userEmail =
      System.getenv("CODEFARM_LOCAL_USER_EMAIL")?.takeIf { it.isNotBlank() } ?: "dev@localhost"

  ApiStarter.start(port, FixedAuthenticationMode(userEmail)).use {
    logger.info("Listening on port {}", it.port)
    Thread.currentThread().join()
  }
}
