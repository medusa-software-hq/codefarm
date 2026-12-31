package software.medusa.codefarm.backend.core.gcp

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import software.medusa.codefarm.backend.core.inquiry.InquiryId
import software.medusa.codefarm.backend.core.messaging.Job

class PubSubMessagingTest {
  @Test
  fun `writes jobs as JSON and reads them back`() {
    val job = Job.AnswerInquiry(InquiryId(UUID.fromString("5f28b123-db19-4a5a-9f28-b123db195f28")))
    val message = """{"type":"answerInquiry","inquiryId":"5f28b123-db19-4a5a-9f28-b123db195f28"}"""

    assertEquals(message, encodeJob(job))
    assertEquals(job, decodeJob(message))
  }

  @Test
  fun `reads no job from what isn't one`() {
    for (message in
        listOf("", "{}", """{"type":"other"}""", """{"type":"answerInquiry","inquiryId":"5"}""")) {
      assertNull(decodeJob(message), message)
    }
  }
}
