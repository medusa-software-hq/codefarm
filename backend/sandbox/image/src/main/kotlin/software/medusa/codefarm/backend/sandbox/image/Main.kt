package software.medusa.codefarm.backend.sandbox.image

import java.net.URI
import java.nio.file.Path
import software.medusa.codefarm.backend.common.requiredEnv
import software.medusa.codefarm.backend.sandbox.SandboxStarter

/** Where the repositories are, and where commands run unless they say otherwise. */
private val workspace = Path.of("/workspace")

/**
 * The daemon in a task's sandbox, as the worker creates its pod: the worker's URL and the sandbox's
 * token come from the pod's environment. Runs until the pod is deleted.
 */
fun main() {
  val workerUrl = URI.create(requiredEnv("CODEFARM_WORKER_URL"))
  val token = requiredEnv("CODEFARM_SANDBOX_TOKEN")

  SandboxStarter.start(workerUrl, token, workspace).use { Thread.currentThread().join() }
}
