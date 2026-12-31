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
import software.medusa.codefarm.backend.core.inquiry.InquiryManager
import software.medusa.codefarm.backend.core.inquiry.InquiryState
import software.medusa.codefarm.backend.core.messaging.Job
import software.medusa.codefarm.backend.core.messaging.ReconciliationRequest
import software.medusa.codefarm.backend.local_helpers.InMemoryTopic
import software.medusa.codefarm.backend.local_helpers.LocalPostgres

class WorkerTest {
  private val jobTopic = InMemoryTopic<Job>()
  private val reconciliationTopic = InMemoryTopic<ReconciliationRequest>()
  private val inquiryManager = InquiryManager(LocalPostgres.createDatabase())

  private fun ask(question: String) {
    jobTopic.publish(Job.AnswerInquiry(inquiryManager.add(question)))
  }

  private fun withWorker(
      languageModel: LanguageModel,
      workerSettings: WorkerSettings = WorkerSettings(),
      test: suspend () -> Unit,
  ) {
    val worker =
        Worker(
            inquiryManager,
            languageModel,
            jobTopic,
            jobTopic,
            reconciliationTopic,
            workerSettings,
        )
    worker.start().use { runBlocking { withTimeout(testTimeout) { test() } } }
  }

  private suspend fun awaitInquiries(condition: (List<Inquiry>) -> Boolean): List<Inquiry> {
    while (true) {
      val inquiries = inquiryManager.listLatest()
      if (condition(inquiries)) return inquiries
      delay(pollInterval)
    }
  }

  private suspend fun awaitResult(): InquiryState = awaitInquiries { inquiries ->
    inquiries.single().state.let { it is InquiryState.Answered || it == InquiryState.Failed }
  }
      .single()
      .state

  @Test
  fun `answers what is asked`() =
      withWorker({ question -> "Answer to $question" }) {
        ask("Question")
        assertEquals(InquiryState.Answered("Answer to Question"), awaitResult())
      }

  @Test
  fun `tries again when the model fails, then gives up`() {
    val callCount = AtomicInteger()
    withWorker({ throw LanguageModelException("Failure ${callCount.incrementAndGet()}") }) {
      ask("Question")
      assertEquals(InquiryState.Failed, awaitResult())
      assertEquals(3, callCount.get())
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
      ask("Question")
      assertEquals(InquiryState.Failed, awaitResult())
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
      ask("Question")
      assertEquals(InquiryState.Answered("Answer"), awaitResult())
      assertEquals(1, callCount.get())
    }
  }

  @Test
  fun `soon finds what a crashed worker left, after its lease expires`() {
    val inquiryId = inquiryManager.add("Question")
    assertNotNull(inquiryManager.claim(inquiryId, 500.milliseconds))

    withWorker({ "Answer" }, WorkerSettings(leaseDuration = 1.seconds)) {
      assertEquals(InquiryState.Answered("Answer"), awaitResult())
    }
  }

  @Test
  fun `finds work whose job was lost when asked to reconcile`() =
      withWorker({ question -> "Answer to $question" }) {
        // Shows that the reconciliation at the start is over
        ask("Published")
        awaitInquiries { inquiries -> inquiries.single().state is InquiryState.Answered }

        inquiryManager.add("Lost")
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
      repeat(3) { ask("Question $it") }
      awaitInquiries { inquiries -> inquiries.count { it.state == InquiryState.InProgress } == 2 }
      delay(300.milliseconds)
      assertEquals(1, inquiryManager.listLatest().count { it.state == InquiryState.Waiting })

      finish.complete(Unit)
      awaitInquiries { inquiries -> inquiries.all { it.state is InquiryState.Answered } }
    }
  }

  @Test
  fun `gives work back when it stops`() {
    withWorker({ awaitCancellation() }) {
      ask("Question")
      awaitInquiries { inquiries -> inquiries.single().state == InquiryState.InProgress }
    }

    val inquiry = inquiryManager.listLatest().single()
    assertEquals(InquiryState.Waiting, inquiry.state)
    assertEquals(0, inquiry.tryCount)
    withWorker({ "Answer" }) { assertEquals(InquiryState.Answered("Answer"), awaitResult()) }
  }

  @Test
  fun `leaves nothing leased, whenever it stops`() {
    repeat(30) { index ->
      ask("Question $index")
      withWorker({ awaitCancellation() }) { delay(index.milliseconds) }
      val states = inquiryManager.listLatest().map { it.state }.toSet()
      assertEquals(setOf<InquiryState>(InquiryState.Waiting), states)
    }
  }

  private companion object {
    val testTimeout = 15.seconds
    val pollInterval = 50.milliseconds
  }
}
