package software.medusa.codefarm.backend.worker

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.core.inquiry.InquiryClaim
import software.medusa.codefarm.backend.core.inquiry.InquiryManager
import software.medusa.codefarm.backend.core.inquiry.LeaseLostException
import software.medusa.codefarm.backend.core.messaging.Job
import software.medusa.codefarm.backend.core.messaging.MessagePublisher
import software.medusa.codefarm.backend.core.messaging.publishOrLeave

/** Answers the inquiries it's given claims to, with [languageModel]. */
class InquiryAnswerer(
    private val inquiryManager: InquiryManager,
    private val languageModel: LanguageModel,
    private val jobPublisher: MessagePublisher<Job>,
    private val workerSettings: WorkerSettings,
) {
  /**
   * Makes the claim's one try, renewing its lease meanwhile. If it's cancelled, it gives the
   * inquiry back. What it doesn't expect, like the database failing, it throws; the lease then
   * expires, and a reconciliation finds the inquiry.
   */
  suspend fun answer(claim: InquiryClaim) {
    val inquiryId = claim.inquiryId.value
    logger.info("Answering the inquiry {}, try {}", inquiryId, claim.tryCount)
    try {
      val answer = answerWhileRenewing(claim)
      withContext(Dispatchers.IO) { inquiryManager.answer(claim, answer) }
      logger.info("Answered the inquiry {}", inquiryId)
    } catch (e: LeaseLostException) {
      logger.warn("Dropped the inquiry {}, as another worker may be on it", inquiryId, e)
    } catch (e: LanguageModelException) {
      failTry(claim, e.message ?: "The language model failed.")
    } catch (_: TimeoutCancellationException) {
      failTry(claim, "The language model took longer than ${workerSettings.tryTimeout}.")
    } catch (e: CancellationException) {
      withContext(NonCancellable + Dispatchers.IO) {
        inquiryManager.release(claim)
        jobPublisher.publishOrLeave(Job.AnswerInquiry(claim.inquiryId))
      }
      logger.info("Gave the inquiry {} back", inquiryId)
      throw e
    }
  }

  private suspend fun answerWhileRenewing(claim: InquiryClaim): String = coroutineScope {
    val renewal = launch { renewRepeatedly(claim) }
    val answer = withTimeout(workerSettings.tryTimeout) { languageModel.answer(claim.question) }
    renewal.cancel()
    answer
  }

  private suspend fun renewRepeatedly(claim: InquiryClaim) {
    while (true) {
      delay(workerSettings.renewalInterval)
      withContext(Dispatchers.IO) { inquiryManager.renew(claim, workerSettings.leaseDuration) }
    }
  }

  private suspend fun failTry(claim: InquiryClaim, failure: String) {
    logger.warn(
        "Try {} at the inquiry {} failed: {}",
        claim.tryCount,
        claim.inquiryId.value,
        failure,
    )
    try {
      withContext(Dispatchers.IO) {
        val isWaiting = inquiryManager.failTry(claim, failure)
        if (isWaiting) jobPublisher.publishOrLeave(Job.AnswerInquiry(claim.inquiryId))
      }
    } catch (e: LeaseLostException) {
      logger.warn("The failed try had lost its lease", e)
    }
  }

  private companion object {
    val logger = LoggerFactory.getLogger(InquiryAnswerer::class.java)
  }
}
