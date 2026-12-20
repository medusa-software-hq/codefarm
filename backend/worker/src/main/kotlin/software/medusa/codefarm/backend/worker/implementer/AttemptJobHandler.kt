package software.medusa.codefarm.backend.worker.implementer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.domain_logic.CiService
import software.medusa.codefarm.backend.domain_logic.CompleteAttemptOutcome
import software.medusa.codefarm.backend.domain_logic.JobClaim
import software.medusa.codefarm.backend.domain_logic.RunService
import software.medusa.codefarm.backend.domain_logic.WorkService
import software.medusa.codefarm.backend.worker.agent.AgentLoop
import software.medusa.codefarm.backend.worker.github.CodeHost
import software.medusa.codefarm.backend.worker.workspace.Workspaces

/**
 * Runs an attempt's implementer until submit is accepted, then submits it. Each try finds the
 * task's workspace, or makes a new generation, brings in what's missing, and carries on the run
 * from its saved items.
 */
class AttemptJobHandler(
    private val work: WorkService,
    private val runs: RunService,
    private val ci: CiService,
    private val loop: AgentLoop,
    workspaces: Workspaces,
    private val codeHost: CodeHost,
    private val limits: AttemptLimits = AttemptLimits(),
) {
  private val taskWorkspaces = TaskWorkspaces(work, workspaces, codeHost, limits)

  suspend fun handle(claim: JobClaim, job: WorkJob.AttemptJob) {
    val context =
        withContext(Dispatchers.IO) { work.getAttemptContext(job.attemptId) }
            ?: return withContext(Dispatchers.IO) { work.finishJob(claim) }
    val (workspace, reset) = taskWorkspaces.open(claim, context)
    val items = withContext(Dispatchers.IO) { runs.listItems(context.runId) }
    val note =
        if (reset && items.isNotEmpty()) {
          WorkspaceNote(
              items.size,
              "Your workspace was reset: what you left there is gone. The repositories were " +
                  "cloned again at the task's branch as last pushed; redo what wasn't pushed.",
          )
        } else null
    val conflicted = taskWorkspaces.conflicted(workspace, context)
    val notes = conflicted.map {
      "Merging the work this task builds on into `${it}` conflicted: resolve the conflicts " +
          "and commit the merge before anything else."
    }
    val tools = ImplementerTools(claim, context, workspace, codeHost, work, ci, limits)
    val submit = loop.run(claim, context.runId, { renderAttempt(context, it, notes, note) }, tools)
    val summary = (submit.arguments["summary"] as? JsonPrimitive)?.content.orEmpty()
    val ignoreCi = (submit.arguments["ignoreCi"] as? JsonPrimitive)?.booleanOrNull ?: false
    when (
        val outcome =
            withContext(Dispatchers.IO) {
              work.completeAttempt(claim, context.attemptId, summary, ignoreCi)
            }
    ) {
      CompleteAttemptOutcome.Completed,
      CompleteAttemptOutcome.Gone -> logger.info("The attempt submitted")
      else -> error("The accepted submission was refused: $outcome")
    }
  }

  private companion object {
    val logger = LoggerFactory.getLogger(AttemptJobHandler::class.java)
  }
}
