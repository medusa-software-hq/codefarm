package software.medusa.codefarm.backend.worker

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.core.inquiry.InquiryManager
import software.medusa.codefarm.backend.core.messaging.Job
import software.medusa.codefarm.backend.core.messaging.MessagePublisher
import software.medusa.codefarm.backend.core.messaging.MessageSubscription
import software.medusa.codefarm.backend.core.messaging.ReconciliationRequest
import software.medusa.codefarm.backend.core.messaging.publishOrLeave

/** How a worker paces itself. */
data class WorkerSettings(
    /** How much work it does at once. */
    val slotCount: Int = 4,
    /** How long work stays the worker's without a renewal, so how soon another may take it over. */
    val leaseDuration: Duration = 1.minutes,
    /** Well within [leaseDuration]. */
    val renewalInterval: Duration = 20.seconds,
    /** How long one try may take. A renewed lease only shows that the worker is alive. */
    val tryTimeout: Duration = 30.seconds,
)

/**
 * Does the work that jobs name. It takes a job only when it has a free slot, and is done with the
 * message once it holds the work's lease: from then on, the database tells what became of it.
 *
 * On request, and as it starts, it reconciles: it publishes jobs for all unattended work, rather
 * than do that itself, so all workers share it.
 */
class Worker(
    private val inquiryManager: InquiryManager,
    languageModel: LanguageModel,
    private val jobPublisher: MessagePublisher<Job>,
    private val jobSubscription: MessageSubscription<Job>,
    private val reconciliationSubscription: MessageSubscription<ReconciliationRequest>,
    private val workerSettings: WorkerSettings = WorkerSettings(),
) {
  private val inquiryAnswerer =
      InquiryAnswerer(inquiryManager, languageModel, jobPublisher, workerSettings)

  /** Works until the result is closed, which gives the unfinished work back. */
  fun start(): AutoCloseable {
    val coroutineScope =
        CoroutineScope(
            SupervisorJob() +
                Dispatchers.Default +
                CoroutineExceptionHandler { _, e -> logger.error("Unexpected failure", e) }
        )
    val slots = Semaphore(workerSettings.slotCount)

    val receivers =
        listOf(
            jobSubscription.receive { job -> takeJob(job, slots, workScope = coroutineScope) },
            reconciliationSubscription.receive { reconcile() },
        )
    coroutineScope.launch { reconcileAfterStart() }
    logger.info("Working")

    return AutoCloseable {
      receivers.forEach { it.close() }
      runBlocking {
        withTimeoutOrNull(stopTimeout) { coroutineScope.coroutineContext.job.cancelAndJoin() }
            ?: logger.warn("Some work didn't stop; its leases will expire")
      }
    }
  }

  /** Waits for a free slot, then starts the job's work in [workScope], if it still needs doing. */
  private suspend fun takeJob(job: Job, slots: Semaphore, workScope: CoroutineScope) {
    slots.acquire()
    var isWorking = false
    try {
      // Once it's claimed, the work must start, if only to be given back
      withContext(NonCancellable) {
        val work = claimWork(job)
        if (work != null) {
          // Atomic, as it must run even if the scope was just cancelled
          workScope
              .launch(start = CoroutineStart.ATOMIC) { work() }
              .invokeOnCompletion { slots.release() }
          isWorking = true
        }
      }
    } finally {
      if (!isWorking) slots.release()
    }
  }

  /** Leases what [job] names, giving what to do with it; null if there's nothing to do. */
  private suspend fun claimWork(job: Job): (suspend () -> Unit)? =
      when (job) {
        is Job.AnswerInquiry ->
            withContext(Dispatchers.IO) {
                  inquiryManager.claim(job.inquiryId, workerSettings.leaseDuration)
                }
                ?.let { claim -> { inquiryAnswerer.answer(claim) } }
      }

  /** Each kind of entity that needs work has its query here. */
  private suspend fun reconcile() =
      withContext(Dispatchers.IO) {
        val inquiryIds = inquiryManager.listUnattended()
        inquiryIds.forEach { jobPublisher.publishOrLeave(Job.AnswerInquiry(it)) }
        logger.info("Reconciled: {} inquiries were unattended", inquiryIds.size)
      }

  /**
   * Finds work a crashed worker left. This one may well have started in its place, before its
   * leases expired, so it looks again once they must have.
   */
  private suspend fun reconcileAfterStart() {
    reconcile()
    delay(workerSettings.leaseDuration)
    reconcile()
  }

  private companion object {
    val stopTimeout = 20.seconds

    val logger = LoggerFactory.getLogger(Worker::class.java)
  }
}
