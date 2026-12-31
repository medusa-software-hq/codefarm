package software.medusa.codefarm.backend.core.inquiry

import java.util.UUID

/** A worker's right to answer an inquiry, for as long as it keeps renewing the lease. */
data class InquiryClaim(
    val inquiryId: InquiryId,
    val leaseId: UUID,
    val question: String,
    /** How many times workers started answering it, this one included. */
    val tryCount: Int,
)

/** The lease expired, and another worker may be answering the inquiry. */
class LeaseLostException(inquiryId: InquiryId) :
    Exception("The lease of the inquiry ${inquiryId.value} is lost.")
