package software.medusa.codefarm.backend.worker.publisher

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.domain_logic.JobClaim
import software.medusa.codefarm.backend.domain_logic.LaterWorkService
import software.medusa.codefarm.backend.domain_logic.WorkService
import software.medusa.codefarm.backend.worker.github.CodeHost

/**
 * Publishes an approved task: takes each of its pull requests out of draft, then records it. Taking
 * one out again is harmless, so a retry does them all again.
 */
class PublishJobHandler(
    private val work: WorkService,
    private val laterWork: LaterWorkService,
    private val codeHost: CodeHost,
) {
  suspend fun handle(claim: JobClaim, job: WorkJob.PublishJob) {
    withContext(Dispatchers.IO) {
      val pullRequests =
          laterWork.getPublication(job.taskId) ?: return@withContext work.finishJob(claim)
      pullRequests.forEach { codeHost.markReadyForReview(it.repository, it.number) }
      laterWork.completePublication(claim, job.taskId)
    }
  }
}
