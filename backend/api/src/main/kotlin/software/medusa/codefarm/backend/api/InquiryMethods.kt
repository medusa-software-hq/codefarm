package software.medusa.codefarm.backend.api

import io.ktor.server.routing.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import software.medusa.codefarm.backend.core.inquiry.Inquiry
import software.medusa.codefarm.backend.core.inquiry.InquiryId
import software.medusa.codefarm.backend.core.inquiry.InquiryReader

@Serializable data class AskInquiryRequest(val question: String)

@Serializable data class AskInquiryResponse(val inquiryId: InquiryId)

@Serializable class ListInquiriesRequest

/** The latest inquiries, newest first. */
@Serializable data class ListInquiriesResponse(val inquiries: List<Inquiry>)

/** Asks inquiries, and follows them until a worker has answered. */
fun Route.inquiryMethods(inquiryReader: InquiryReader, inquiryAsker: InquiryAsker) {
  rpc<AskInquiryRequest, AskInquiryResponse>("askInquiry") { request ->
    val inquiryId = withContext(Dispatchers.IO) { inquiryAsker.ask(request.question) }
    AskInquiryResponse(inquiryId)
  }

  rpc<ListInquiriesRequest, ListInquiriesResponse>("listInquiries") {
    val inquiries = withContext(Dispatchers.IO) { inquiryReader.listLatest() }
    ListInquiriesResponse(inquiries)
  }
}
