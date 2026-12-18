package software.medusa.codefarm.backend.worker.workspace

import java.io.IOException
import kotlin.time.Duration
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.domain_logic.WorkspaceLink

/**
 * What a command did: its exit code, null if it was killed at its timeout, and its output's end.
 */
data class CommandResult(val exitCode: Int?, val output: String)

/**
 * The VM a task's agent works in. Paths are relative to its work folder, where the repositories
 * are, each at `owner/name`.
 */
interface Workspace {
  /** Runs [command] with Bash in [directory], answering its exit code and its output's end. */
  suspend fun run(command: String, directory: String = ".", timeout: Duration): CommandResult

  /** The file's bytes; null if there's no such file. */
  suspend fun readFile(path: String): ByteArray?

  /** Writes the file, and the folders it's in, replacing it if it exists. */
  suspend fun writeFile(path: String, content: ByteArray)
}

/** Where workspaces come from. */
interface Workspaces {
  /** Opens the workspace [link] names if it's still there; null if it was collected. */
  suspend fun reopen(link: WorkspaceLink): Workspace?

  /** Creates the task's workspace of [generation]. */
  suspend fun create(task: TaskId, generation: Int): Pair<WorkspaceLink, Workspace>
}

/** Reaching the workspace failed; the job is retried, and finds it again or makes a new one. */
class WorkspaceException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** How much of a command's output the agent is shown: its end, where errors usually are. */
const val maxCommandOutput = 30_000

/** Quotes [text] for Bash, as one word. */
fun shellQuoted(text: String) = "'${text.replace("'", "'\\''")}'"
