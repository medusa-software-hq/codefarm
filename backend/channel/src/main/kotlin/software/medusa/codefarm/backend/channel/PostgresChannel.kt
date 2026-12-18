package software.medusa.codefarm.backend.channel

import java.sql.Connection
import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.Flow
import org.postgresql.PGConnection
import org.postgresql.PGNotification
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.core.AiReviewRunId
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.RunId
import software.medusa.codefarm.backend.core.TaskRunId

/**
 * The herald, the lookout and the bell across processes, through Postgres' LISTEN and NOTIFY: what
 * any process announces, every process hears, the one that announced it included.
 *
 * Announcing notifies over [dataSource]. Hearing holds one connection of its own, from [listen],
 * outside the pool, and passes what it hears to this process' [InMemoryChannel] and
 * [InMemoryJobBell]. Signals may be lost while that connection is down, so on each (re)connection
 * every watcher reads again and the bell rings: Postgres stays the source of truth.
 */
class PostgresChannel(
    private val dataSource: DataSource,
    listen: () -> Connection,
) : ChangeHerald, ChangeLookout, JobBell, AutoCloseable {
  private val local = InMemoryChannel()
  private val bell = InMemoryJobBell()

  private val listener = Listener(listen, local, bell)

  override fun announceCycleChange(id: CycleId) = notify(changesChannel, "cycle:${id.value}")

  override fun announceRunChange(id: RunId) =
      notify(
          changesChannel,
          when (id) {
            is TaskRunId -> "task-run:${id.value}"
            is AiReviewRunId -> "review-run:${id.value}"
          },
      )

  override fun announceCiChange(commit: CommitHash) = notify(changesChannel, "ci:${commit.value}")

  override fun watchCycle(id: CycleId): Flow<Unit> = local.watchCycle(id)

  override fun watchRun(id: RunId): Flow<Unit> = local.watchRun(id)

  override fun watchCi(commit: CommitHash): Flow<Unit> = local.watchCi(commit)

  override fun ring() = notify(jobsChannel, "")

  override suspend fun awaitRing(until: Instant?) = bell.awaitRing(until)

  override fun close() = listener.close()

  /** Notifies [channel]; a signal that can't be sent is lost, like any signal may be. */
  private fun notify(channel: String, payload: String) {
    try {
      dataSource.connection.use { connection ->
        connection.prepareStatement("SELECT pg_notify(?, ?)").use {
          it.setString(1, channel)
          it.setString(2, payload)
          it.execute()
        }
      }
    } catch (e: SQLException) {
      logger.warn("Failed to announce {} on {}", payload, channel, e)
    }
  }

  private companion object {
    val logger = LoggerFactory.getLogger(PostgresChannel::class.java)
  }
}

private const val changesChannel = "codefarm_changes"
private const val jobsChannel = "codefarm_jobs"

/** Hears what every process announces, on a thread and a connection of its own. */
private class Listener(
    private val listen: () -> Connection,
    private val local: InMemoryChannel,
    private val bell: InMemoryJobBell,
) : AutoCloseable {
  @Volatile private var closed = false

  private val thread =
      thread(name = "postgres-channel", isDaemon = true) {
        while (!closed) {
          try {
            hear()
          } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            if (!closed) {
              logger.warn("Lost the connection that listens for changes; reconnecting", e)
              sleepQuietly(reconnectAfterMillis)
            }
          }
        }
      }

  override fun close() {
    closed = true
    thread.interrupt()
    thread.join(TimeUnit.SECONDS.toMillis(closeTimeoutSeconds))
  }

  /** Listens until the connection fails or this closes. */
  private fun hear() {
    listen().use { connection ->
      connection.autoCommit = true
      connection.createStatement().use {
        it.execute("LISTEN $changesChannel")
        it.execute("LISTEN $jobsChannel")
      }
      logger.info("Listening for changes and jobs")
      // What was announced while nobody listened is lost: read everything again
      local.announceEverything()
      bell.ring()

      val pg = connection.unwrap(PGConnection::class.java)
      var lastCheck = System.nanoTime()
      while (!closed) {
        pg.getNotifications(waitMillis.toInt())?.forEach(::dispatch)
        // A connection dropped without a word only shows when something is sent over it
        if (System.nanoTime() - lastCheck > TimeUnit.MILLISECONDS.toNanos(checkEveryMillis)) {
          connection.createStatement().use { it.execute("SELECT 1") }
          lastCheck = System.nanoTime()
        }
      }
    }
  }

  private fun dispatch(notification: PGNotification) {
    if (notification.name == jobsChannel) {
      bell.ring()
      return
    }
    val (kind, value) =
        notification.parameter.split(':', limit = 2).let { it[0] to it.getOrNull(1) }
    try {
      when (kind) {
        "cycle" -> local.announceCycleChange(CycleId(UUID.fromString(value)))
        "task-run" -> local.announceRunChange(TaskRunId(UUID.fromString(value)))
        "review-run" -> local.announceRunChange(AiReviewRunId(UUID.fromString(value)))
        "ci" -> local.announceCiChange(CommitHash(value.orEmpty()))
        else -> logger.warn("Ignored an unknown change: {}", notification.parameter)
      }
    } catch (e: IllegalArgumentException) {
      logger.warn("Ignored a malformed change: {}", notification.parameter, e)
    }
  }

  private fun sleepQuietly(millis: Long) {
    try {
      Thread.sleep(millis)
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
    }
  }

  private companion object {
    const val waitMillis = 1_000L
    const val checkEveryMillis = 30_000L
    const val reconnectAfterMillis = 5_000L
    const val closeTimeoutSeconds = 5L
    val logger = LoggerFactory.getLogger(Listener::class.java)
  }
}
