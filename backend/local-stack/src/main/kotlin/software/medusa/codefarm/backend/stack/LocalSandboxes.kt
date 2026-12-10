package software.medusa.codefarm.backend.stack

import java.net.URI
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import software.medusa.codefarm.backend.sandbox.SandboxHandle
import software.medusa.codefarm.backend.sandbox.SandboxStarter
import software.medusa.codefarm.backend.worker.SandboxProvider

/**
 * Tasks' sandboxes on this machine: each a daemon in this process, with a temporary directory as
 * its workspace. Not isolated at all: commands run as the developer, with whatever they can reach.
 */
class LocalSandboxes(private val workerUrl: URI) : SandboxProvider, AutoCloseable {
  private class Running(
      val token: String,
      val handle: SandboxHandle,
      val workspace: java.nio.file.Path,
  )

  private val running = ConcurrentHashMap<String, Running>()

  override fun tokenOf(name: String): String? = running[name]?.token

  override fun start(name: String, token: String) {
    val workspace = Files.createTempDirectory("codefarm-$name-")
    running[name] = Running(token, SandboxStarter.start(workerUrl, token, workspace), workspace)
  }

  override fun delete(name: String) {
    running.remove(name)?.let {
      it.handle.close()
      it.workspace.toFile().deleteRecursively()
    }
  }

  override fun close() = running.keys.forEach(::delete)
}
