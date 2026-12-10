package software.medusa.codefarm.backend.worker

import java.time.Duration

private val defaultLease = Duration.ofMinutes(1)

private val defaultHeartbeat = defaultLease.dividedBy(3)

/** How the worker runs its jobs; the defaults are what it runs with in the cluster. */
data class WorkerSettings(
    /** How many jobs the worker runs at once. */
    val concurrency: Int = 4,
    /** How long a job is held without its worker renewing it, before another worker may take it. */
    val lease: Duration = defaultLease,
    /** How often the worker renews the leases of its jobs. */
    val heartbeat: Duration = defaultHeartbeat,
    /**
     * How often the worker looks for jobs nobody told it about, e.g. ones a stopped worker held.
     * Rare, so that the database can suspend between them.
     */
    val sweepInterval: Duration = Duration.ofHours(1),
    /** How many times the model may be asked to answer one message, as it calls tools. */
    val maxSteps: Int = 20,
    /** How many times a job is started, e.g. after its worker stopped, before it fails. */
    val maxAttempts: Int = 3,
)
