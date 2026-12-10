package software.medusa.codefarm.backend.worker

import java.nio.file.Path
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import software.medusa.codefarm.backend.sandbox.Command
import software.medusa.codefarm.backend.sandbox.CommandResult
import software.medusa.codefarm.backend.sandbox.ReadFile
import software.medusa.codefarm.backend.sandbox.Receive
import software.medusa.codefarm.backend.sandbox.Run
import software.medusa.codefarm.backend.sandbox.Send
import software.medusa.codefarm.backend.sandbox.WriteFile

/**
 * Where tasks' sandboxes run: pods in the cluster, or processes on a developer's machine. A sandbox
 * starts its daemon, which dials the worker with the token it was started with; the provider is
 * told nothing else, so the sandbox holds no other secret.
 */
interface SandboxProvider {
  /** The token of the sandbox named [name], if it's running, e.g. as the last worker left it. */
  fun tokenOf(name: String): String?

  /** Starts a sandbox named [name], whose daemon dials the worker with [token]. */
  fun start(name: String, token: String)

  /** Deletes the sandbox named [name], if there is one. */
  fun delete(name: String)
}

/** A sandbox failed, e.g. it didn't start or stopped answering; the run can't go on. */
class SandboxException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** How long a sandbox may take to dial in: a node may have to start for it first. */
private val connectTimeout = Duration.ofMinutes(10)

/** How long a daemon may not ask for commands, while one waits for it, before it's given up on. */
private val silenceTimeout = Duration.ofSeconds(90)

/** How long a command other than [Run] may take, e.g. moving a large bundle. */
private val transferTimeout = Duration.ofMinutes(10)

/** How often a wait checks whether the run was cancelled. */
private const val waitStepMillis = 500L

private const val tokenBytes = 32

private val random = SecureRandom()

/** Sandboxes are named after their tasks. */
private fun sandboxName(taskId: UUID) = "task-$taskId"

/**
 * The tasks' sandboxes this worker talks to, by the tokens their daemons dial in with. A task's
 * sandbox outlives a worker that stops, so the next one carries on in it.
 */
class Sandboxes(private val provider: SandboxProvider) {
  private val channels = ConcurrentHashMap<String, Channel>()

  /** The channel of the sandbox that dialed in with [token], if it's one of the worker's. */
  fun channelOf(token: String): Channel? = channels[token]

  /**
   * Opens the task's sandbox, starting it unless it's running, and waits for its daemon to dial in.
   * Closing it forgets it, but leaves it running; [delete] deletes it.
   */
  fun open(taskId: UUID, cancellation: Cancellation): Sandbox {
    val name = sandboxName(taskId)
    val token =
        provider.tokenOf(name)
            ?: Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(ByteArray(tokenBytes).also(random::nextBytes))
                .also { provider.start(name, it) }

    val channel = Channel()
    channels[token] = channel
    val sandbox = Sandbox(channel, cancellation) { channels.remove(token, channel) }

    try {
      val deadline = System.nanoTime() + connectTimeout.toNanos()
      while (channel.lastSeen == 0L) {
        cancellation.throwIfCancelled()
        if (System.nanoTime() > deadline) throw SandboxException("The sandbox didn't start")
        Thread.sleep(waitStepMillis)
      }
    } catch (@Suppress("TooGenericExceptionCaught") exception: RuntimeException) {
      sandbox.close()
      throw exception
    }

    return sandbox
  }

  fun delete(taskId: UUID) = provider.delete(sandboxName(taskId))
}

/** What passes between the worker and one sandbox's daemon. */
class Channel {
  /** The commands waiting for the daemon to ask for them. */
  val commands = LinkedBlockingQueue<Command>()

  /** The results of the commands sent, as they come. */
  val results = ConcurrentHashMap<Long, CompletableFuture<CommandResult>>()

  /** The files commands move: to send for a [Receive], to write for a [Send]. */
  val blobs = ConcurrentHashMap<Long, Path>()

  /** When the daemon last asked for a command, by [System.nanoTime]; 0 before it ever did. */
  @Volatile var lastSeen = 0L

  fun seen() {
    lastSeen = System.nanoTime()
  }
}

private val commandIds = AtomicLong()

/** A task's sandbox, which the agent's tools work in through its daemon. */
class Sandbox(
    private val channel: Channel,
    private val cancellation: Cancellation,
    private val onClose: () -> Unit,
) : AutoCloseable {
  /** Runs [command] with Bash in [directory], killing it after [timeout]. */
  fun run(command: String, directory: String = ".", timeout: Duration): CommandResult =
      send(timeout.plus(silenceTimeout)) { Run(it, command, directory, timeout.toSeconds()) }

  fun readFile(path: String): String =
      succeeded(send(transferTimeout) { ReadFile(it, path) }).output

  fun writeFile(path: String, content: String) {
    succeeded(send(transferTimeout) { WriteFile(it, path, content) })
  }

  /** Copies the worker's file [from] into the sandbox, at [to]. */
  fun copyIn(from: Path, to: String) {
    succeeded(send(transferTimeout, from) { Receive(it, to) })
  }

  /** Copies the sandbox's file [from] into the worker's, at [to]. */
  fun copyOut(from: String, to: Path) {
    succeeded(send(transferTimeout, to) { Send(it, from) })
  }

  override fun close() = onClose()

  private fun succeeded(result: CommandResult): CommandResult {
    result.error?.let { throw ToolException(it) }
    return result
  }

  private fun send(
      timeout: Duration,
      blob: Path? = null,
      command: (Long) -> Command,
  ): CommandResult {
    val id = commandIds.incrementAndGet()
    val result = CompletableFuture<CommandResult>()
    channel.results[id] = result
    blob?.let { channel.blobs[id] = it }

    try {
      channel.commands.put(command(id))
      val deadline = System.nanoTime() + timeout.toNanos()
      while (true) {
        cancellation.throwIfCancelled()
        try {
          return result.get(waitStepMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
          // Still running, or not asked for yet
        } catch (exception: ExecutionException) {
          throw SandboxException(exception.cause?.message ?: "The command failed", exception)
        }

        val now = System.nanoTime()
        val undelivered = channel.commands.any { it.id == id }
        if (undelivered && now - channel.lastSeen > silenceTimeout.toNanos()) {
          throw SandboxException("The sandbox stopped answering")
        }
        if (now > deadline) throw SandboxException("The sandbox didn't answer in time")
      }
    } finally {
      channel.commands.removeIf { it.id == id }
      channel.results.remove(id)
      channel.blobs.remove(id)
    }
  }
}
