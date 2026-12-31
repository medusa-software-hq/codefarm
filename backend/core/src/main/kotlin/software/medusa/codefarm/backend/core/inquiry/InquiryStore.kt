package software.medusa.codefarm.backend.core.inquiry

import org.jooq.DSLContext
import org.jooq.impl.DSL
import software.medusa.codefarm.backend.core.storage.jooq.Tables.INQUIRIES

/** The inquiries in the database, each method within its caller's transaction. */
internal object InquiryStore {
  private val isLeased = INQUIRIES.LEASE_UNTIL.gt(DSL.currentOffsetDateTime())

  fun insert(dslContext: DSLContext, inquiryId: InquiryId, question: String) {
    dslContext
        .insertInto(INQUIRIES)
        .set(INQUIRIES.ID, inquiryId.value)
        .set(INQUIRIES.QUESTION, question)
        .execute()
  }

  /** The latest [limit] inquiries, newest first. */
  fun list(dslContext: DSLContext, limit: Int): List<Inquiry> {
    val isInProgress = DSL.field(isLeased)
    return dslContext
        .select(INQUIRIES.asterisk(), isInProgress)
        .from(INQUIRIES)
        .orderBy(INQUIRIES.ASKED_AT.desc(), INQUIRIES.ID)
        .limit(limit)
        .fetch { record ->
          val answer = record[INQUIRIES.ANSWER]
          val failure = record[INQUIRIES.FAILURE]
          Inquiry(
              id = InquiryId(record[INQUIRIES.ID]),
              question = record[INQUIRIES.QUESTION],
              askedAt = record[INQUIRIES.ASKED_AT].toInstant(),
              state =
                  when {
                    answer != null -> InquiryState.Answered(answer)
                    failure != null -> InquiryState.Failed(failure)
                    record[isInProgress] == true -> InquiryState.InProgress
                    else -> InquiryState.Waiting
                  },
              tryCount = record[INQUIRIES.TRY_COUNT],
          )
        }
  }
}
