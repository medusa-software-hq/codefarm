package software.medusa.codefarm.backend.core.inquiry

import java.util.UUID
import javax.sql.DataSource
import kotlin.time.Duration
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.core.storage.Database

/**
 * Keeps inquiries, and who is working on them, in [dataSource]'s database. Its methods block.
 *
 * It doesn't bring workers to an inquiry: whoever makes one wait for work publishes a job for it.
 */
class InquiryManager(dataSource: DataSource) : InquiryReader {
  private val database = Database(dataSource)

  /** Saves [question], which then waits for a worker. */
  fun add(question: String): InquiryId {
    val inquiryId = InquiryId(UUID.randomUUID())
    database.transaction { dslContext -> InquiryQueries.insert(dslContext, inquiryId, question) }
    return inquiryId
  }

  override fun listLatest(): List<Inquiry> = database.transaction { dslContext ->
    InquiryQueries.list(dslContext, latestInquiryCount)
  }

  /**
   * Starts a try at answering the inquiry, which others can't until [leaseDuration] passes without
   * [renew]. Gives null if there's nothing to do: another worker is on it, or it's finished, if
   * only now, as it was tried too often.
   */
  fun claim(inquiryId: InquiryId, leaseDuration: Duration): InquiryClaim? =
      database.transaction { dslContext ->
        val claim = InquiryQueries.lease(dslContext, inquiryId, leaseDuration, maxTryCount)
        if (claim == null) {
          if (InquiryQueries.failIfTriedOut(dslContext, inquiryId, maxTryCount)) {
            logger.warn("The inquiry {} failed, as its last worker stopped", inquiryId.value)
          }
        }
        claim
      }

  /** Holds the claim for another [leaseDuration]; throws [LeaseLostException] if it's lost. */
  fun renew(claim: InquiryClaim, leaseDuration: Duration) =
      withClaim(claim) { dslContext -> InquiryQueries.renewLease(dslContext, claim, leaseDuration) }

  /** Finishes the inquiry; throws [LeaseLostException] if the claim is lost. */
  fun answer(claim: InquiryClaim, answer: String) =
      withClaim(claim) { dslContext -> InquiryQueries.answer(dslContext, claim, answer) }

  /**
   * Ends a failed try, and tells whether the inquiry now waits for another; if not, that was the
   * last one, and the inquiry is finished. Throws [LeaseLostException] if the claim is lost.
   */
  fun failTry(claim: InquiryClaim): Boolean {
    val hasTriesLeft = claim.tryCount < maxTryCount
    withClaim(claim) { dslContext ->
      if (hasTriesLeft) InquiryQueries.release(dslContext, claim, claim.tryCount)
      else InquiryQueries.fail(dslContext, claim)
    }
    return hasTriesLeft
  }

  /**
   * Gives the inquiry back as if the try hadn't started, for another worker to answer; throws
   * [LeaseLostException] if the claim is lost.
   */
  fun release(claim: InquiryClaim) =
      withClaim(claim) { dslContext ->
        InquiryQueries.release(dslContext, claim, claim.tryCount - 1)
      }

  /** The unfinished inquiries that nobody is on, oldest first. */
  fun listUnattended(): List<InquiryId> = database.transaction { dslContext ->
    InquiryQueries.listUnattended(dslContext)
  }

  private fun withClaim(claim: InquiryClaim, write: (DSLContext) -> Boolean) {
    val isHeld = database.transaction { dslContext -> write(dslContext) }
    if (!isHeld) throw LeaseLostException(claim.inquiryId)
  }

  companion object {
    /** How many times workers try to answer an inquiry before it fails. */
    const val maxTryCount = 3

    private const val latestInquiryCount = 50

    private val logger = LoggerFactory.getLogger(InquiryManager::class.java)
  }
}
