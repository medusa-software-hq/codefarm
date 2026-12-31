package software.medusa.codefarm.backend.core.inquiry

import java.util.UUID
import javax.sql.DataSource
import kotlin.time.Duration
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.core.messaging.Job
import software.medusa.codefarm.backend.core.messaging.MessagePublisher
import software.medusa.codefarm.backend.core.messaging.PublishingException
import software.medusa.codefarm.backend.core.storage.Database

/**
 * Asks and answers inquiries, kept in [dataSource]'s database. Its methods block.
 *
 * An inquiry's row alone says whether it needs work and who is on it. The jobs that [jobPublisher]
 * publishes only bring workers to it: [publishUnattended] makes up for lost ones.
 */
class InquiryService(dataSource: DataSource, private val jobPublisher: MessagePublisher<Job>) {
  private val database = Database(dataSource)

  /** Saves [question], for a worker to answer. */
  fun ask(question: String): InquiryId {
    val inquiryId = InquiryId(UUID.randomUUID())
    database.transaction { dslContext -> InquiryStore.insert(dslContext, inquiryId, question) }
    publishJob(inquiryId)
    return inquiryId
  }

  /** The latest inquiries, newest first. */
  fun listLatest(): List<Inquiry> = database.transaction { dslContext ->
    InquiryStore.list(dslContext, latestInquiryCount)
  }

  /**
   * Starts a try at answering the inquiry, which others can't until [leaseDuration] passes without
   * [renew]. Gives null if there's nothing to do: another worker is on it, or it's finished, if
   * only now, as it was tried too often.
   */
  fun claim(inquiryId: InquiryId, leaseDuration: Duration): InquiryClaim? =
      database.transaction { dslContext ->
        val claim = InquiryStore.lease(dslContext, inquiryId, leaseDuration, maxTryCount)
        if (claim == null) {
          val failure = "Its workers stopped before answering, $maxTryCount times."
          InquiryStore.failIfTriedOut(dslContext, inquiryId, maxTryCount, failure)
        }
        claim
      }

  /** Holds the claim for another [leaseDuration]; throws [LeaseLostException] if it's lost. */
  fun renew(claim: InquiryClaim, leaseDuration: Duration) =
      withClaim(claim) { dslContext -> InquiryStore.renewLease(dslContext, claim, leaseDuration) }

  /** Finishes the inquiry; throws [LeaseLostException] if the claim is lost. */
  fun answer(claim: InquiryClaim, answer: String) =
      withClaim(claim) { dslContext -> InquiryStore.finish(dslContext, claim, answer = answer) }

  /**
   * Ends a failed try, so another can start, or finishes the inquiry if it was the last one; throws
   * [LeaseLostException] if the claim is lost.
   */
  fun failTry(claim: InquiryClaim, failure: String) {
    if (claim.tryCount >= maxTryCount) {
      withClaim(claim) { dslContext -> InquiryStore.finish(dslContext, claim, failure = failure) }
    } else {
      withClaim(claim) { dslContext -> InquiryStore.release(dslContext, claim, claim.tryCount) }
      publishJob(claim.inquiryId)
    }
  }

  /**
   * Gives the inquiry back as if the try hadn't started, for another worker to answer; throws
   * [LeaseLostException] if the claim is lost.
   */
  fun release(claim: InquiryClaim) {
    withClaim(claim) { dslContext -> InquiryStore.release(dslContext, claim, claim.tryCount - 1) }
    publishJob(claim.inquiryId)
  }

  /** Publishes a job for each unfinished inquiry that nobody is on, and gives their number. */
  fun publishUnattended(): Int {
    val inquiryIds = database.transaction { dslContext -> InquiryStore.listUnattended(dslContext) }
    inquiryIds.forEach { publishJob(it) }
    return inquiryIds.size
  }

  private fun withClaim(claim: InquiryClaim, write: (DSLContext) -> Boolean) {
    val isHeld = database.transaction { dslContext -> write(dslContext) }
    if (!isHeld) throw LeaseLostException(claim.inquiryId)
  }

  private fun publishJob(inquiryId: InquiryId) {
    try {
      jobPublisher.publish(Job.AnswerInquiry(inquiryId))
    } catch (e: PublishingException) {
      logger.error("The inquiry {} waits for the next reconciliation", inquiryId.value, e)
    }
  }

  companion object {
    /** How many times workers try to answer an inquiry before it fails. */
    const val maxTryCount = 3

    private const val latestInquiryCount = 50

    private val logger = LoggerFactory.getLogger(InquiryService::class.java)
  }
}
