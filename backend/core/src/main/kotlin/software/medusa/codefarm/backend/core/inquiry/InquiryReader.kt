package software.medusa.codefarm.backend.core.inquiry

/** Reads inquiries. Its methods block. */
interface InquiryReader {
  /** The latest inquiries, newest first. */
  fun listLatest(): List<Inquiry>
}
