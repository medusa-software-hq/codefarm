package software.medusa.codefarm.backend.worker

import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.domain_logic.JobClaim
import software.medusa.codefarm.backend.worker.implementer.AttemptJobHandler
import software.medusa.codefarm.backend.worker.implementer.InquiryJobHandler
import software.medusa.codefarm.backend.worker.publisher.PublishJobHandler
import software.medusa.codefarm.backend.worker.reviewer.AiReviewJobHandler

/** Hands each job to the handler of its kind. */
class WorkHandlers(
    private val attempts: AttemptJobHandler,
    private val aiReviews: AiReviewJobHandler,
    private val inquiries: InquiryJobHandler,
    private val publications: PublishJobHandler,
) : JobHandler {
  override suspend fun handle(claim: JobClaim) {
    when (val job = claim.job) {
      is WorkJob.AttemptJob -> attempts.handle(claim, job)
      is WorkJob.AiReviewJob -> aiReviews.handle(claim, job)
      is WorkJob.InquiryJob -> inquiries.handle(claim, job)
      is WorkJob.PublishJob -> publications.handle(claim, job)
    }
  }
}
