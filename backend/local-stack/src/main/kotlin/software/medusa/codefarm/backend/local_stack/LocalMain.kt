package software.medusa.codefarm.backend.local_stack

import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.web_api.ApiStarter
import software.medusa.codefarm.backend.web_api.fixedCallerSource

private const val port = 8080

private val logger = LoggerFactory.getLogger("software.medusa.codefarm.backend.local_stack.Main")

/**
 * Codefarm on a developer's machine, with `CODEFARM_LOCAL_CALLER` (or `dev@localhost`) as the one
 * caller, as there is no IAP.
 */
fun main() {
  val caller = System.getenv("CODEFARM_LOCAL_CALLER")?.takeIf { it.isNotBlank() } ?: "dev@localhost"

  ApiStarter.start(port, fixedCallerSource(caller)).use {
    logger.info("Listening on port {}", it.port)
    Thread.currentThread().join()
  }
}
