package software.medusa.codefarm.backend.api

import kotlin.test.Test
import kotlin.test.assertEquals
import software.medusa.codefarm.backend.core.inquiry.InquiryManager
import software.medusa.codefarm.backend.core.messaging.Job
import software.medusa.codefarm.backend.core.messaging.PublishingException
import software.medusa.codefarm.backend.local_helpers.LocalPostgres

class InquiryAskerTest {
  private val inquiryManager = InquiryManager(LocalPostgres.createDatabase())

  @Test
  fun `saves an inquiry, then publishes its job`() {
    val publishedJobs = mutableListOf<Job>()
    val inquiryAsker = InquiryAsker(inquiryManager) { job -> publishedJobs += job }

    val inquiryId = inquiryAsker.ask("Question")
    assertEquals(inquiryId, inquiryManager.listLatest().single().id)
    assertEquals(listOf<Job>(Job.AnswerInquiry(inquiryId)), publishedJobs)
  }

  @Test
  fun `leaves an inquiry for a reconciliation when publishing fails`() {
    val inquiryAsker = InquiryAsker(inquiryManager) { throw PublishingException("Disconnected") }

    val inquiryId = inquiryAsker.ask("Question")
    assertEquals(listOf(inquiryId), inquiryManager.listUnattended())
  }
}
