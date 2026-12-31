package software.medusa.codefarm.backend.core.inquiry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import software.medusa.codefarm.backend.local_helpers.LocalPostgres

class InquiryManagerTest {
  private val inquiryManager = InquiryManager(LocalPostgres.createDatabase())

  private fun onlyInquiry(): Inquiry = inquiryManager.listLatest().single()

  @Test
  fun `lists what was asked, newest first, waiting for an answer`() {
    val firstInquiryId = inquiryManager.add("What's the weather in Paris?")
    val secondInquiryId = inquiryManager.add("And in Warsaw?")

    val inquiries = inquiryManager.listLatest()
    assertEquals(listOf(secondInquiryId, firstInquiryId), inquiries.map { it.id })
    assertEquals(
        listOf("And in Warsaw?", "What's the weather in Paris?"),
        inquiries.map { it.question },
    )
    assertEquals(setOf<InquiryState>(InquiryState.Waiting), inquiries.map { it.state }.toSet())
  }

  @Test
  fun `one worker at a time answers an inquiry, once`() {
    val inquiryId = inquiryManager.add("Question")

    val claim = assertNotNull(inquiryManager.claim(inquiryId, 1.minutes))
    assertEquals("Question", claim.question)
    assertEquals(InquiryState.InProgress, onlyInquiry().state)
    assertNull(inquiryManager.claim(inquiryId, 1.minutes))

    inquiryManager.answer(claim, "Answer")
    assertEquals(InquiryState.Answered("Answer"), onlyInquiry().state)
    assertNull(inquiryManager.claim(inquiryId, 1.minutes))
  }

  @Test
  fun `a worker that lost its lease can't write anymore`() {
    val inquiryId = inquiryManager.add("Question")
    val lostClaim = assertNotNull(inquiryManager.claim(inquiryId, 0.seconds))
    assertEquals(InquiryState.Waiting, onlyInquiry().state)
    val claim = assertNotNull(inquiryManager.claim(inquiryId, 1.minutes))

    assertFailsWith<LeaseLostException> { inquiryManager.answer(lostClaim, "Late") }
    assertFailsWith<LeaseLostException> { inquiryManager.failTry(lostClaim, "Late") }
    assertFailsWith<LeaseLostException> { inquiryManager.release(lostClaim) }
    assertFailsWith<LeaseLostException> { inquiryManager.renew(lostClaim, 1.minutes) }

    inquiryManager.renew(claim, 1.minutes)
    inquiryManager.answer(claim, "Answer")
    assertEquals(InquiryState.Answered("Answer"), onlyInquiry().state)
  }

  @Test
  fun `waits after a failed try, and fails after the last one`() {
    val inquiryId = inquiryManager.add("Question")
    repeat(InquiryManager.maxTryCount) { index ->
      assertEquals(InquiryState.Waiting, onlyInquiry().state)
      val claim = assertNotNull(inquiryManager.claim(inquiryId, 1.minutes))
      val isWaiting = inquiryManager.failTry(claim, "Failure ${index + 1}")
      assertEquals(index + 1 < InquiryManager.maxTryCount, isWaiting)
    }

    assertEquals(InquiryState.Failed("Failure 3"), onlyInquiry().state)
  }

  @Test
  fun `fails an inquiry whose workers keep crashing`() {
    val inquiryId = inquiryManager.add("Question")
    repeat(InquiryManager.maxTryCount) { assertNotNull(inquiryManager.claim(inquiryId, 0.seconds)) }

    assertNull(inquiryManager.claim(inquiryId, 1.minutes))
    assertEquals(
        InquiryState.Failed("Its workers stopped before answering, 3 times."),
        onlyInquiry().state,
    )
  }

  @Test
  fun `an inquiry given back can be claimed at once, and the try doesn't count`() {
    val inquiryId = inquiryManager.add("Question")
    inquiryManager.release(assertNotNull(inquiryManager.claim(inquiryId, 1.minutes)))

    assertEquals(0, onlyInquiry().tryCount)
    assertNotNull(inquiryManager.claim(inquiryId, 1.minutes))
  }

  @Test
  fun `lists unattended inquiries alone`() {
    val attendedInquiryId = inquiryManager.add("Attended")
    assertNotNull(inquiryManager.claim(attendedInquiryId, 1.minutes))
    val answeredInquiryId = inquiryManager.add("Answered")
    inquiryManager.answer(
        assertNotNull(inquiryManager.claim(answeredInquiryId, 1.minutes)),
        "Answer",
    )
    val abandonedInquiryId = inquiryManager.add("Abandoned")
    assertNotNull(inquiryManager.claim(abandonedInquiryId, 0.seconds))
    val newInquiryId = inquiryManager.add("New")

    assertEquals(listOf(abandonedInquiryId, newInquiryId), inquiryManager.listUnattended())
  }
}
