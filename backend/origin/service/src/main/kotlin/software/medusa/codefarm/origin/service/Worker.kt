package software.medusa.codefarm.origin.service

import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.StartupEvent
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.runtime.event.annotation.EventListener
import jakarta.annotation.PreDestroy
import jakarta.inject.Singleton
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger(Worker::class.java)

/**
 * Runs the agent on the jobs the service queues, a few at a time. The service tells it when there's
 * a new job; otherwise it looks for jobs only rarely, so the database can suspend while idle.
 */
@Singleton
@Requires(property = roleProperty, notEquals = serviceRole)
class Worker(
    private val jobStore: JobStore,
    private val agent: Agent,
    private val configuration: WorkerConfiguration,
) {
  private val running = ConcurrentHashMap<ClaimedJob, Cancellation>()

  private val slots = Semaphore(configuration.concurrency)

  /** Released to make the loop look for jobs now. */
  private val wakeUps = Semaphore(0)

  private val scheduler = Executors.newSingleThreadScheduledExecutor {
    Thread(it, "worker-heartbeat").apply { isDaemon = true }
  }

  private val jobThreads = Executors.newVirtualThreadPerTaskExecutor()

  @Volatile private var stopping = false

  @EventListener
  fun onStartup(@Suppress("UNUSED_PARAMETER") event: StartupEvent) {
    Thread.ofPlatform().name("worker-loop").daemon().start(::loop)

    scheduler.scheduleWithFixedDelay(
        ::renewLeases,
        configuration.heartbeat.toMillis(),
        configuration.heartbeat.toMillis(),
        TimeUnit.MILLISECONDS,
    )

    // Jobs a stopped worker held are free to take once their leases run out
    scheduler.schedule(::wake, configuration.lease.toMillis(), TimeUnit.MILLISECONDS)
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
      wakeUps.tryAcquire(configuration.sweepInterval.toMillis(), TimeUnit.MILLISECONDS)
      // One look serves every wake-up so far
      wakeUps.drainPermits()
    }
  }

  private fun takeJobs() {
    while (!stopping && slots.tryAcquire()) {
      val job =
          try {
            jobStore.claim(configuration.lease)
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
          agent.run(job, cancellation)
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
            jobStore.renew(job, configuration.lease)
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
  @PreDestroy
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

/** Where the service tells the worker there's a job; reached only from within the cluster. */
@Controller("/impl/worker")
@Requires(property = roleProperty, notEquals = serviceRole)
class WorkerController(private val worker: Worker) {
  @Post("/wake")
  fun wake(): HttpResponse<*> {
    worker.wake()
    return HttpResponse.accepted<Any>()
  }
}
