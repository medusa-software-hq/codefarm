package software.medusa.codefarm.backend.worker

import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import software.medusa.codefarm.backend.core.inquiry.Inquiry
import software.medusa.codefarm.backend.core.inquiry.InquiryService
import software.medusa.codefarm.backend.core.inquiry.InquiryState
import software.medusa.codefarm.backend.core.messaging.Job
import software.medusa.codefarm.backend.core.messaging.PublishingException
import software.medusa.codefarm.backend.core.messaging.ReconciliationRequest
import software.medusa.codefarm.backend.local_helpers.InMemoryTopic
import software.medusa.codefarm.backend.local_helpers.LocalPostgres

class WorkerTest {
  private val jobTopic = InMemoryTopic<Job>()
  private val reconciliationTopic = InMemoryTopic<ReconciliationRequest>()
  private val dataSource = LocalPostgres.createDatabase()
  private val inquiryService = InquiryService(dataSource, jobTopic)

  /** Its jobs get lost. */
  private val disconnectedInquiryService =
      InquiryService(dataSource) { throw PublishingException("Disconnected") }

  private fun withWorker(
      languageModel: LanguageModel,
      workerSettings: WorkerSettings = WorkerSettings(),
      test: suspend () -> Unit,
  ) {
    val worker =
        Worker(inquiryService, languageModel, jobTopic, reconciliationTopic, workerSettings)
    worker.start().use { runBlocking { withTimeout(testTimeout) { test() } } }
  }

  private suspend fun awaitInquiries(condition: (List<Inquiry>) -> Boolean): List<Inquiry> {
    while (true) {
      val inquiries = inquiryService.listLatest()
      if (condition(inquiries)) return inquiries
      delay(pollInterval)
    }
  }

  private suspend fun awaitResult(): InquiryState = awaitInquiries { inquiries ->
    inquiries.single().state.let { it is InquiryState.Answered || it is InquiryState.Failed }
  }
      .single()
      .state

  @Test
  fun `answers what is asked`() =
      withWorker({ question -> "Answer to $question" }) {
        inquiryService.ask("Question")
        assertEquals(InquiryState.Answered("Answer to Question"), awaitResult())
      }

  @Test
  fun `tries again when the model fails, then gives up`() {
    val callCount = AtomicInteger()
    withWorker({ throw LanguageModelException("Failure ${callCount.incrementAndGet()}") }) {
      inquiryService.ask("Question")
      assertEquals(InquiryState.Failed("Failure 3"), awaitResult())
    }
  }

  @Test
  fun `gives up on a model that hangs, though it renews the lease`() {
    val workerSettings =
        WorkerSettings(
            leaseDuration = 200.milliseconds,
            renewalInterval = 50.milliseconds,
            tryTimeout = 500.milliseconds,
        )
    withWorker({ awaitCancellation() }, workerSettings) {
      inquiryService.ask("Question")
      assertEquals(InquiryState.Failed("The language model took longer than 500ms."), awaitResult())
    }
  }

  @Test
  fun `renews the lease for as long as it works`() {
    val callCount = AtomicInteger()
    val workerSettings =
        WorkerSettings(leaseDuration = 1.seconds, renewalInterval = 200.milliseconds)
    val languageModel = LanguageModel {
      callCount.incrementAndGet()
      delay(2.seconds)
      "Answer"
    }
    withWorker(languageModel, workerSettings) {
      inquiryService.ask("Question")
      assertEquals(InquiryState.Answered("Answer"), awaitResult())
      assertEquals(1, callCount.get())
    }
  }

  @Test
  fun `soon finds what a crashed worker left, after its lease expires`() {
    val inquiryId = disconnectedInquiryService.ask("Question")
    assertNotNull(disconnectedInquiryService.claim(inquiryId, 500.milliseconds))

    withWorker({ "Answer" }, WorkerSettings(leaseDuration = 1.seconds)) {
      assertEquals(InquiryState.Answered("Answer"), awaitResult())
    }
  }

  @Test
  fun `finds work whose job was lost when asked to reconcile`() =
      withWorker({ question -> "Answer to $question" }) {
        // Shows that the reconciliation at the start is over
        inquiryService.ask("Published")
        awaitInquiries { inquiries -> inquiries.single().state is InquiryState.Answered }

        disconnectedInquiryService.ask("Lost")
        reconciliationTopic.publish(ReconciliationRequest)
        awaitInquiries { inquiries -> inquiries.all { it.state is InquiryState.Answered } }
      }

  @Test
  fun `takes no more work than it has slots for`() {
    val finish = CompletableDeferred<Unit>()
    val languageModel = LanguageModel {
      finish.await()
      "Answer"
    }
    withWorker(languageModel, WorkerSettings(slotCount = 2)) {
      repeat(3) { inquiryService.ask("Question $it") }
      awaitInquiries { inquiries -> inquiries.count { it.state == InquiryState.InProgress } == 2 }
      delay(300.milliseconds)
      assertEquals(1, inquiryService.listLatest().count { it.state == InquiryState.Waiting })

      finish.complete(Unit)
      awaitInquiries { inquiries -> inquiries.all { it.state is InquiryState.Answered } }
    }
  }

  @Test
  fun `gives work back when it stops`() {
    withWorker({ awaitCancellation() }) {
      inquiryService.ask("Question")
      awaitInquiries { inquiries -> inquiries.single().state == InquiryState.InProgress }
    }

    val inquiry = inquiryService.listLatest().single()
    assertEquals(InquiryState.Waiting, inquiry.state)
    assertEquals(0, inquiry.tryCount)
    withWorker({ "Answer" }) { assertEquals(InquiryState.Answered("Answer"), awaitResult()) }
  }

  private companion object {
    val testTimeout = 15.seconds
    val pollInterval = 50.milliseconds
  }
}
