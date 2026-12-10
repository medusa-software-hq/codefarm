package software.medusa.codefarm.backend.worker

import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.storage.ClaimedJob
import software.medusa.codefarm.backend.storage.JobProgress
import software.medusa.codefarm.backend.storage.JobStore

private val logger = LoggerFactory.getLogger(Publisher::class.java)

/**
 * Publishes the work submitted on a task, once it was reviewed as the task asks: opens a pull
 * request from the task's branch in each repository the agent submitted to, or updates the one
 * open, with the title and description the agent gave.
 */
class Publisher(
    private val jobStore: JobStore,
    private val progress: JobProgress,
    private val codeHost: CodeHost,
    private val settings: WorkerSettings,
) {
  fun run(job: ClaimedJob, cancellation: Cancellation) {
    if (job.attempts > settings.maxAttempts) {
      jobStore.finish(
          job,
          "failed",
          "Publishing was started ${job.attempts - 1} times and never ended",
      )
      return
    }

    try {
      val task = progress.task(job)
      for (repository in task.repositories) {
        val title = repository.title ?: continue
        cancellation.throwIfCancelled()
        if (
            !progress.setStep(job, "Opening the pull request in ${repository.name}", settings.lease)
        ) {
          return
        }
        val url =
            codeHost.openPullRequest(
                repository.name,
                task.branch,
                title,
                repository.description.orEmpty(),
            )
        progress.setPullRequest(job, repository.name, url)
      }
      jobStore.finish(job, "done")
    } catch (_: CancelledException) {
      logger.info("Job {} was stopped", job.id)
    } catch (exception: CodeHostException) {
      logger.warn("Publishing failed in job {}", job.id, exception)
      jobStore.finish(job, "failed", exception.message)
    }
  }
}
