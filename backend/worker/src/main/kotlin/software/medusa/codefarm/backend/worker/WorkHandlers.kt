package software.medusa.codefarm.backend.worker

import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.service.JobClaim
import software.medusa.codefarm.backend.worker.implementer.AttemptJobHandler
import software.medusa.codefarm.backend.worker.reviewer.AiReviewJobHandler

/** A job of a kind whose handler comes in a later step; it fails, and is retried later. */
class NoHandlerException(job: WorkJob) : RuntimeException("Nothing handles $job yet")

/** Hands each job to the handler of its kind. */
class WorkHandlers(
    private val attempts: AttemptJobHandler,
    private val aiReviews: AiReviewJobHandler,
) : JobHandler {
  override suspend fun handle(claim: JobClaim) {
    when (val job = claim.job) {
      is WorkJob.AttemptJob -> attempts.handle(claim, job)
      is WorkJob.AiReviewJob -> aiReviews.handle(claim, job)
      is WorkJob.InquiryJob,
      is WorkJob.PublishJob -> throw NoHandlerException(job)
    }
  }
}
