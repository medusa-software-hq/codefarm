package software.medusa.codefarm.backend.core

/**
 * Thrown when a worker writes under a claim it no longer holds: another worker may own the job by
 * then, so this one drops it.
 */
class LeaseLostException(id: JobId) : RuntimeException("Lost the lease of job ${id.value}")
