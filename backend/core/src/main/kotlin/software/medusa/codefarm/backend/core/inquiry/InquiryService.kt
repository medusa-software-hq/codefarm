package software.medusa.codefarm.backend.core.inquiry

import java.util.UUID
import javax.sql.DataSource
import software.medusa.codefarm.backend.core.storage.Database

/** Asks and answers inquiries, kept in [dataSource]'s database. Its methods block. */
class InquiryService(dataSource: DataSource) {
  private val database = Database(dataSource)

  /** Saves [question], to be answered later. */
  fun ask(question: String): InquiryId {
    val inquiryId = InquiryId(UUID.randomUUID())
    database.transaction { dslContext -> InquiryStore.insert(dslContext, inquiryId, question) }
    return inquiryId
  }

  /** The latest inquiries, newest first. */
  fun listLatest(): List<Inquiry> = database.transaction { dslContext ->
    InquiryStore.list(dslContext, latestInquiryCount)
  }

  private companion object {
    const val latestInquiryCount = 50
  }
}
