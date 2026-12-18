package software.medusa.codefarm.backend.worker.reviewer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import software.medusa.codefarm.backend.core.Feedback
import software.medusa.codefarm.backend.core.Verdict
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.domain_logic.JobClaim
import software.medusa.codefarm.backend.domain_logic.WorkService
import software.medusa.codefarm.backend.worker.agent.AgentLoop
import software.medusa.codefarm.backend.worker.github.CodeHost

/** Runs an AI review round's reviewer until it gives a verdict, then records it. */
class AiReviewJobHandler(
    private val work: WorkService,
    private val loop: AgentLoop,
    private val codeHost: CodeHost,
) {
  suspend fun handle(claim: JobClaim, job: WorkJob.AiReviewJob) {
    val context =
        withContext(Dispatchers.IO) { work.getAiReviewContext(job.roundId) }
            ?: return withContext(Dispatchers.IO) { work.finishJob(claim) }
    val call =
        ReviewerTools(context, codeHost).use { tools ->
          loop.run(claim, context.runId, { renderReview(context, it) }, tools)
        }
    val approved = (call.arguments["approved"] as? JsonPrimitive)?.booleanOrNull == true
    val verdict =
        if (approved) Verdict.Approved
        else
            Verdict.ChangesRequested(
                Feedback((call.arguments["feedback"] as JsonPrimitive).content)
            )
    withContext(Dispatchers.IO) { work.completeAiReview(claim, job.roundId, verdict) }
  }
}
