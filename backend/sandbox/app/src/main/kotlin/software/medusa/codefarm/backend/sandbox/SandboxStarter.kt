package software.medusa.codefarm.backend.sandbox

import java.net.URI
import java.nio.file.Path

/** The sandbox's daemon, running; closing it stops it. */
fun interface SandboxHandle : AutoCloseable {
  override fun close()
}

/** Sandbox starter. */
data object SandboxStarter {
  /**
   * Starts the daemon, running in [workspace] the commands the worker at [workerUrl] sends for the
   * sandbox [token] names.
   */
  fun start(workerUrl: URI, token: String, workspace: Path): SandboxHandle {
    val daemon = Daemon(workerUrl, token, workspace)
    val thread = Thread.ofPlatform().name("sandbox-daemon").daemon().start(daemon::run)

    return SandboxHandle {
      daemon.stop()
      thread.interrupt()
    }
  }
}
