package software.medusa.codefarm.backend.web_api

import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import kotlinx.serialization.Serializable
import software.medusa.codefarm.backend.core.InquiryId
import software.medusa.codefarm.backend.core.TaskAttemptId
import software.medusa.codefarm.backend.core.Verdict
import software.medusa.codefarm.backend.domain_logic.AskInquiryOutcome
import software.medusa.codefarm.backend.domain_logic.ReviewService
import software.medusa.codefarm.backend.domain_logic.SubmitHumanReviewOutcome

@Serializable data class AskInquiryRequest(val attemptId: TaskAttemptId, val question: String)

@Serializable data class AskInquiryResponse(val id: InquiryId)

@Serializable
data class SubmitHumanReviewRequest(val attemptId: TaskAttemptId, val verdict: Verdict)

@Serializable class SubmitHumanReviewResponse

private fun noSuchAttempt() =
    error(HttpStatusCode.NotFound, "no_such_attempt", "There is no such attempt.")

private fun notInHumanReview() =
    error(
        HttpStatusCode.Conflict,
        "not_in_human_review",
        "The attempt isn't waiting for a person's review.",
    )

private fun inquiryOpen() =
    error(
        HttpStatusCode.Conflict,
        "inquiry_open",
        "The agent is still answering the last question.",
    )

fun Route.reviewMethods(service: ReviewService) {
  rpc("askInquiry") { caller, request: AskInquiryRequest ->
    when (val outcome = service.askInquiry(caller, request.attemptId, request.question)) {
      is AskInquiryOutcome.Asked -> ok(AskInquiryResponse(outcome.id))
      AskInquiryOutcome.NoSuchAttempt -> noSuchAttempt()
      AskInquiryOutcome.NotInHumanReview -> notInHumanReview()
      AskInquiryOutcome.InquiryOpen -> inquiryOpen()
      AskInquiryOutcome.BlankQuestion ->
          error(HttpStatusCode.BadRequest, "blank_question", "The question is empty.")
    }
  }

  rpc("submitHumanReview") { caller, request: SubmitHumanReviewRequest ->
    when (service.submitHumanReview(caller, request.attemptId, request.verdict)) {
      SubmitHumanReviewOutcome.Submitted -> ok(SubmitHumanReviewResponse())
      SubmitHumanReviewOutcome.NoSuchAttempt -> noSuchAttempt()
      SubmitHumanReviewOutcome.NotInHumanReview -> notInHumanReview()
      SubmitHumanReviewOutcome.InquiryOpen -> inquiryOpen()
      SubmitHumanReviewOutcome.BlankFeedback ->
          error(HttpStatusCode.BadRequest, "blank_feedback", "The feedback is empty.")
    }
  }
}
