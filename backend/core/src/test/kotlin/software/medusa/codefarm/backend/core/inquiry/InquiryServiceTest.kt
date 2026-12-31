package software.medusa.codefarm.backend.core.inquiry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import software.medusa.codefarm.backend.core.messaging.Job
import software.medusa.codefarm.backend.core.messaging.PublishingException
import software.medusa.codefarm.backend.local_helpers.LocalPostgres

class InquiryServiceTest {
  private val publishedJobs = mutableListOf<Job>()
  private var isPublishingBroken = false

  private val inquiryService =
      InquiryService(LocalPostgres.createDatabase()) { job ->
        if (isPublishingBroken) throw PublishingException("Broken")
        publishedJobs += job
      }

  private fun onlyInquiry(): Inquiry = inquiryService.listLatest().single()

  @Test
  fun `lists what was asked, newest first, waiting for an answer`() {
    val firstInquiryId = inquiryService.ask("What's the weather in Paris?")
    val secondInquiryId = inquiryService.ask("And in Warsaw?")

    val inquiries = inquiryService.listLatest()
    assertEquals(listOf(secondInquiryId, firstInquiryId), inquiries.map { it.id })
    assertEquals(
        listOf("And in Warsaw?", "What's the weather in Paris?"),
        inquiries.map { it.question },
    )
    assertEquals(setOf<InquiryState>(InquiryState.Waiting), inquiries.map { it.state }.toSet())
    assertEquals(
        listOf<Job>(Job.AnswerInquiry(firstInquiryId), Job.AnswerInquiry(secondInquiryId)),
        publishedJobs,
    )
  }

  @Test
  fun `one worker at a time answers an inquiry, once`() {
    val inquiryId = inquiryService.ask("Question")

    val claim = assertNotNull(inquiryService.claim(inquiryId, 1.minutes))
    assertEquals("Question", claim.question)
    assertEquals(InquiryState.InProgress, onlyInquiry().state)
    assertNull(inquiryService.claim(inquiryId, 1.minutes))

    inquiryService.answer(claim, "Answer")
    assertEquals(InquiryState.Answered("Answer"), onlyInquiry().state)
    assertNull(inquiryService.claim(inquiryId, 1.minutes))
  }

  @Test
  fun `a worker that lost its lease can't write anymore`() {
    val inquiryId = inquiryService.ask("Question")
    val lostClaim = assertNotNull(inquiryService.claim(inquiryId, 0.seconds))
    assertEquals(InquiryState.Waiting, onlyInquiry().state)
    val claim = assertNotNull(inquiryService.claim(inquiryId, 1.minutes))

    assertFailsWith<LeaseLostException> { inquiryService.answer(lostClaim, "Late") }
    assertFailsWith<LeaseLostException> { inquiryService.failTry(lostClaim, "Late") }
    assertFailsWith<LeaseLostException> { inquiryService.release(lostClaim) }
    assertFailsWith<LeaseLostException> { inquiryService.renew(lostClaim, 1.minutes) }

    inquiryService.renew(claim, 1.minutes)
    inquiryService.answer(claim, "Answer")
    assertEquals(InquiryState.Answered("Answer"), onlyInquiry().state)
  }

  @Test
  fun `fails after the last failed try, publishing a job for each try before`() {
    val inquiryId = inquiryService.ask("Question")
    repeat(InquiryService.maxTryCount) { index ->
      assertEquals(InquiryState.Waiting, onlyInquiry().state)
      assertEquals(index + 1, publishedJobs.size)
      val claim = assertNotNull(inquiryService.claim(inquiryId, 1.minutes))
      inquiryService.failTry(claim, "Failure ${index + 1}")
    }

    assertEquals(InquiryState.Failed("Failure 3"), onlyInquiry().state)
    assertEquals(InquiryService.maxTryCount, publishedJobs.size)
  }

  @Test
  fun `fails an inquiry whose workers keep crashing`() {
    val inquiryId = inquiryService.ask("Question")
    repeat(InquiryService.maxTryCount) { assertNotNull(inquiryService.claim(inquiryId, 0.seconds)) }

    assertNull(inquiryService.claim(inquiryId, 1.minutes))
    assertEquals(
        InquiryState.Failed("Its workers stopped before answering, 3 times."),
        onlyInquiry().state,
    )
  }

  @Test
  fun `an inquiry given back can be claimed at once, and the try doesn't count`() {
    val inquiryId = inquiryService.ask("Question")
    inquiryService.release(assertNotNull(inquiryService.claim(inquiryId, 1.minutes)))

    assertEquals(0, onlyInquiry().tryCount)
    assertEquals(2, publishedJobs.size)
    assertNotNull(inquiryService.claim(inquiryId, 1.minutes))
  }

  @Test
  fun `publishes jobs again for unattended inquiries alone`() {
    val attendedInquiryId = inquiryService.ask("Attended")
    assertNotNull(inquiryService.claim(attendedInquiryId, 1.minutes))
    val answeredInquiryId = inquiryService.ask("Answered")
    inquiryService.answer(
        assertNotNull(inquiryService.claim(answeredInquiryId, 1.minutes)),
        "Answer",
    )
    val abandonedInquiryId = inquiryService.ask("Abandoned")
    assertNotNull(inquiryService.claim(abandonedInquiryId, 0.seconds))
    isPublishingBroken = true
    val unpublishedInquiryId = inquiryService.ask("Unpublished")
    isPublishingBroken = false
    publishedJobs.clear()

    assertEquals(2, inquiryService.publishUnattended())
    assertEquals(
        listOf<Job>(Job.AnswerInquiry(abandonedInquiryId), Job.AnswerInquiry(unpublishedInquiryId)),
        publishedJobs,
    )
  }
}
