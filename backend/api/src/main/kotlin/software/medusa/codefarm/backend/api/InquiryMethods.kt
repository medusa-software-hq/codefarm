package software.medusa.codefarm.backend.api

import io.ktor.server.routing.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import software.medusa.codefarm.backend.core.inquiry.Inquiry
import software.medusa.codefarm.backend.core.inquiry.InquiryReader
import software.medusa.codefarm.backend.core.inquiry.InquiryState

@Serializable data class AskInquiryRequest(val question: String)

@Serializable data class AskInquiryResponse(val inquiryId: String)

@Serializable class ListInquiriesRequest

/** The latest inquiries, newest first. */
@Serializable data class ListInquiriesResponse(val inquiries: List<InquiryDump>)

@Serializable
data class InquiryDump(
    val id: String,
    val question: String,
    /** In ISO 8601. */
    val askedAt: String,
    val state: InquiryStateDump,
    val tryCount: Int,
)

/** Told apart by its `type`. */
@Serializable
sealed interface InquiryStateDump {
  @Serializable @SerialName("waiting") data object Waiting : InquiryStateDump

  @Serializable @SerialName("inProgress") data object InProgress : InquiryStateDump

  @Serializable @SerialName("answered") data class Answered(val answer: String) : InquiryStateDump

  @Serializable @SerialName("failed") data class Failed(val failure: String) : InquiryStateDump
}

private fun Inquiry.dump() =
    InquiryDump(
        id = id.value.toString(),
        question = question,
        askedAt = askedAt.toString(),
        state =
            when (val state = state) {
              InquiryState.Waiting -> InquiryStateDump.Waiting
              InquiryState.InProgress -> InquiryStateDump.InProgress
              is InquiryState.Answered -> InquiryStateDump.Answered(state.answer)
              is InquiryState.Failed -> InquiryStateDump.Failed(state.failure)
            },
        tryCount = tryCount,
    )

/** Asks inquiries, and follows them until a worker has answered. */
fun Route.inquiryMethods(inquiryReader: InquiryReader, inquiryAsker: InquiryAsker) {
  rpc<AskInquiryRequest, AskInquiryResponse>("askInquiry") { request ->
    val inquiryId = withContext(Dispatchers.IO) { inquiryAsker.ask(request.question) }
    AskInquiryResponse(inquiryId.value.toString())
  }

  rpc<ListInquiriesRequest, ListInquiriesResponse>("listInquiries") {
    val inquiries = withContext(Dispatchers.IO) { inquiryReader.listLatest() }
    ListInquiriesResponse(inquiries.map { it.dump() })
  }
}
