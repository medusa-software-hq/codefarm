package software.medusa.codefarm.backend.worker.workspace

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.domain_logic.WorkspaceLink

/**
 * Workspaces as folders under [root] on this machine, for local runs and tests. Commands run as
 * this process's user, unisolated: never in production.
 */
class LocalWorkspaces(private val root: Path) : Workspaces {
  override suspend fun reopen(link: WorkspaceLink): Workspace? {
    val folder = root.resolve(link.externalRef)
    return if (link.provider == provider && folder.exists()) LocalWorkspace(folder) else null
  }

  override suspend fun create(task: TaskId, generation: Int): Pair<WorkspaceLink, Workspace> {
    val name = "${task.value}-g$generation"
    val folder = root.resolve(name).createDirectories()
    return WorkspaceLink(generation, provider, name) to LocalWorkspace(folder)
  }

  private companion object {
    const val provider = "local"
  }
}

private class LocalWorkspace(private val folder: Path) : Workspace {
  override suspend fun run(command: String, directory: String, timeout: Duration): CommandResult =
      withContext(Dispatchers.IO) {
        val output = Files.createTempFile("codefarm-", ".out")
        try {
          val process =
              ProcessBuilder("bash", "-c", command)
                  .directory(folder.resolve(directory).toFile())
                  .redirectErrorStream(true)
                  .redirectOutput(output.toFile())
                  .start()
          val exited = process.waitFor(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
          if (!exited) process.destroyForcibly().waitFor()
          val bytes = output.readBytes()
          CommandResult(
              if (exited) process.exitValue() else null,
              bytes.takeLast(maxCommandOutput).toByteArray().decodeToString(),
          )
        } finally {
          Files.deleteIfExists(output)
        }
      }

  override suspend fun readFile(path: String): ByteArray? =
      withContext(Dispatchers.IO) {
        folder.resolve(path).takeIf { Files.isRegularFile(it) }?.readBytes()
      }

  override suspend fun writeFile(path: String, content: ByteArray) {
    withContext(Dispatchers.IO) {
      val file = folder.resolve(path)
      file.parent.createDirectories()
      file.writeBytes(content)
    }
  }
}
