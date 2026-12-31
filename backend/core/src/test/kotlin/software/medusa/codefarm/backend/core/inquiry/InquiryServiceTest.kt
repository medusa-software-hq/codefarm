package software.medusa.codefarm.backend.core.inquiry

import kotlin.test.Test
import kotlin.test.assertEquals
import software.medusa.codefarm.backend.local_helpers.LocalPostgres

class InquiryServiceTest {
  private val inquiryService = InquiryService(LocalPostgres.createDatabase())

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
  }
}
