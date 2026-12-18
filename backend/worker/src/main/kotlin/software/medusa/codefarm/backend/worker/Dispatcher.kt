package software.medusa.codefarm.backend.worker

import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import software.medusa.codefarm.backend.channel.JobBell
import software.medusa.codefarm.backend.core.LeaseLostException
import software.medusa.codefarm.backend.domain_logic.JobClaim
import software.medusa.codefarm.backend.domain_logic.WorkService

/**
 * Does one claimed job. It calls services at its start and end, and makes external calls in
 * between; the job ends in the transaction of its result. Throwing fails the job, to be retried.
 */
fun interface JobHandler {
  suspend fun handle(claim: JobClaim)
}

/** How the dispatcher paces itself. */
data class DispatcherSettings(
    /** How many jobs run at once. */
    val capacity: Int = 8,
    /** How long a claim holds without renewal. */
    val lease: Duration = 2.minutes,
    /** How often a held lease is renewed: well within [lease]. */
    val renewEvery: Duration = 30.seconds,
    /** How long to wait before claiming again after the database failed. */
    val pauseAfterError: Duration = 10.seconds,
)

/**
 * Claims jobs until none are left, then sleeps until the bell rings or the next retry or lease is
 * due. It never polls: Postgres stays the source of truth, and a lost ring only delays work.
 */
class Dispatcher(
    private val work: WorkService,
    private val bell: JobBell,
    private val handler: JobHandler,
    private val settings: DispatcherSettings = DispatcherSettings(),
) {
  /** Runs until cancelled; then gives back the jobs it holds, so the next worker needn't wait. */
  suspend fun run(): Unit = supervisorScope {
    val slots = Semaphore(settings.capacity)
    while (isActive) {
      slots.acquire()
      val claim = claimNext()
      if (claim == null) {
        slots.release()
        awaitWork()
      } else {
        launch(MDCContext(mdcWith("job", claim.id.value.toString()))) {
          try {
            handle(claim)
          } finally {
            slots.release()
          }
        }
      }
    }
  }

  private suspend fun claimNext(): JobClaim? =
      try {
        io { work.claimJob(settings.lease.toJavaDuration()) }
      } catch (e: CancellationException) {
        throw e
      } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        logger.error("Failed to claim a job", e)
        delay(settings.pauseAfterError)
        null
      }

  /** Sleeps until the bell rings or the next job is due; a database error only shortens it. */
  private suspend fun awaitWork() {
    val until =
        try {
          io { work.nextDueAt() }
        } catch (e: CancellationException) {
          throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
          logger.error("Failed to read when the next job is due", e)
          Instant.now().plus(settings.pauseAfterError.toJavaDuration())
        }
    bell.awaitRing(until = until)
  }

  private suspend fun handle(claim: JobClaim) {
    logger.info("Handling {} (tries so far: {})", claim.job, claim.tries)
    try {
      coroutineScope {
        val renewal = launch { keepLease(claim) }
        handler.handle(claim)
        renewal.cancel()
      }
      logger.info("Handled the job")
    } catch (e: LeaseLostException) {
      logger.warn("Dropped the job: {}", e.message)
    } catch (e: CancellationException) {
      if (currentCoroutineContext().isActive) {
        fail(claim, e)
      } else {
        withContext(NonCancellable) { giveBack(claim) }
        throw e
      }
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
      fail(claim, e)
    }
  }

  /** Renews the lease until cancelled; throws once it's lost, which cancels the handler. */
  private suspend fun keepLease(claim: JobClaim) {
    while (true) {
      delay(settings.renewEvery)
      if (!io { work.renewLease(claim, settings.lease.toJavaDuration()) }) {
        throw LeaseLostException(claim.id)
      }
    }
  }

  private suspend fun fail(claim: JobClaim, error: Throwable) {
    logger.error("The job failed", error)
    try {
      io { work.failJob(claim, error.stackTraceToString()) }
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
      logger.error("Failed to record the failure; the lease will expire instead", e)
    }
  }

  private suspend fun giveBack(claim: JobClaim) {
    try {
      io { work.releaseJob(claim) }
      logger.info("Gave the job back")
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
      logger.warn("Failed to give the job back; its lease will expire instead", e)
    }
  }

  private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

  private companion object {
    val logger = LoggerFactory.getLogger(Dispatcher::class.java)
  }
}

private fun mdcWith(key: String, value: String): Map<String, String> =
    MDC.getCopyOfContextMap().orEmpty() + (key to value)
