package software.medusa.codefarm.backend.worker

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.storage.ClaimedJob
import software.medusa.codefarm.backend.storage.JobStore

private val logger = LoggerFactory.getLogger(Worker::class.java)

/**
 * Runs the jobs the service queues, a few at a time: the agent on its tasks' work and reviews, and
 * the publisher on their publishing. The service tells it when there's a new job; otherwise it
 * looks for jobs only rarely, so the database can suspend while idle.
 */
class Worker(
    private val jobStore: JobStore,
    private val agent: Agent,
    private val publisher: Publisher,
    private val settings: WorkerSettings,
) {
  private val running = ConcurrentHashMap<ClaimedJob, Cancellation>()

  private val slots = Semaphore(settings.concurrency)

  /** Released to make the loop look for jobs now. */
  private val wakeUps = Semaphore(0)

  private val scheduler = Executors.newSingleThreadScheduledExecutor {
    Thread(it, "worker-heartbeat").apply { isDaemon = true }
  }

  private val jobThreads = Executors.newVirtualThreadPerTaskExecutor()

  @Volatile private var stopping = false

  /** Starts looking for jobs, now and whenever woken, and renewing the leases of those it runs. */
  fun start() {
    Thread.ofPlatform().name("worker-loop").daemon().start(::loop)

    scheduler.scheduleWithFixedDelay(
        ::renewLeases,
        settings.heartbeat.toMillis(),
        settings.heartbeat.toMillis(),
        TimeUnit.MILLISECONDS,
    )

    // Jobs a stopped worker held are free to take once their leases run out
    scheduler.schedule(::wake, settings.lease.toMillis(), TimeUnit.MILLISECONDS)
  }

  /** Looks for jobs now, e.g. as the service queued one. */
  fun wake() {
    wakeUps.release()
  }

  private fun loop() {
    while (!stopping) {
      try {
        takeJobs()
      } catch (@Suppress("TooGenericExceptionCaught") exception: Exception) {
        logger.warn("Looking for jobs failed", exception)
      }
      wakeUps.tryAcquire(settings.sweepInterval.toMillis(), TimeUnit.MILLISECONDS)
      // One look serves every wake-up so far
      wakeUps.drainPermits()
    }
  }

  private fun takeJobs() {
    while (!stopping && slots.tryAcquire()) {
      val job =
          try {
            jobStore.claim(settings.lease)
          } catch (@Suppress("TooGenericExceptionCaught") exception: Exception) {
            slots.release()
            throw exception
          }

      if (job == null) {
        slots.release()
        return
      }

      val cancellation = Cancellation()
      running[job] = cancellation
      logger.info("Running job {}, attempt {}", job.id, job.attempts)

      jobThreads.execute {
        try {
          if (job.kind == "publish") publisher.run(job, cancellation)
          else agent.run(job, cancellation)
        } catch (@Suppress("TooGenericExceptionCaught") exception: Exception) {
          logger.error("Job {} failed unexpectedly", job.id, exception)
          runCatching { jobStore.finish(job, "failed", "The worker failed unexpectedly") }
        } finally {
          running.remove(job)
          slots.release()
          // A slot is free, and more jobs may be waiting
          wake()
        }
      }
    }
  }

  /** Keeps the jobs held, and stops those that were cancelled or taken over. */
  private fun renewLeases() {
    for ((job, cancellation) in running) {
      val held =
          try {
            jobStore.renew(job, settings.lease)
          } catch (@Suppress("TooGenericExceptionCaught") exception: Exception) {
            logger.warn("Renewing job {} failed", job.id, exception)
            continue
          }
      if (!held) cancellation.cancel()
    }
  }

  /**
   * Stops the jobs being run and gives them back, so the next worker carries on with them from
   * their last saved step.
   */
  fun stop() {
    stopping = true
    wake()
    scheduler.shutdownNow()
    for ((job, cancellation) in running) {
      cancellation.cancel()
      runCatching { jobStore.release(job) }
    }
    jobThreads.shutdown()
  }
}
