package software.medusa.codefarm.origin.service

import io.micronaut.context.annotation.ConfigurationProperties
import java.time.Duration

/** The property naming what a process does: `service`, `worker`, or `all`, as locally. */
const val roleProperty = "codefarm.role"

/** The service answers the API, and queues jobs for the worker. */
const val serviceRole = "service"

/** The worker runs the agent, answering the jobs the service queues. */
const val workerRole = "worker"

@ConfigurationProperties("codefarm.worker")
class WorkerConfiguration {
  /**
   * Where the service tells the worker there's a job, e.g. `http://worker`; none in one process.
   */
  var url: String? = null

  /** How many jobs the worker runs at once. */
  var concurrency: Int = 4

  /** How long a job is held without its worker renewing it, before another worker may take it. */
  var lease: Duration = Duration.ofSeconds(60)

  /** How often the worker renews the leases of its jobs. */
  var heartbeat: Duration = Duration.ofSeconds(20)

  /**
   * How often the worker looks for jobs nobody told it about, e.g. ones a stopped worker held.
   * Rare, so that the database can suspend between them.
   */
  var sweepInterval: Duration = Duration.ofHours(1)

  /** How many times the model may be asked to answer one message, as it calls tools. */
  var maxSteps: Int = 20

  /** How many times a job is started, e.g. after its worker stopped, before it fails. */
  var maxAttempts: Int = 3
}
