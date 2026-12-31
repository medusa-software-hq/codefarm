package software.medusa.codefarm.backend.api

import software.medusa.codefarm.backend.core.inquiry.InquiryId
import software.medusa.codefarm.backend.core.inquiry.InquiryManager
import software.medusa.codefarm.backend.core.messaging.Job
import software.medusa.codefarm.backend.core.messaging.MessagePublisher
import software.medusa.codefarm.backend.core.messaging.publishOrLeave

/** Asks inquiries, for a worker to answer. */
class InquiryAsker(
    private val inquiryManager: InquiryManager,
    private val jobPublisher: MessagePublisher<Job>,
) {
  /** Saves [question], then calls a worker to it. Blocks. */
  fun ask(question: String): InquiryId {
    val inquiryId = inquiryManager.add(question)
    jobPublisher.publishOrLeave(Job.AnswerInquiry(inquiryId))
    return inquiryId
  }
}
