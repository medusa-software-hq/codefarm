package software.medusa.codefarm.backend.worker.implementer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import software.medusa.codefarm.backend.core.RunItem
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.domain_logic.CiService
import software.medusa.codefarm.backend.domain_logic.InquiryContext
import software.medusa.codefarm.backend.domain_logic.JobClaim
import software.medusa.codefarm.backend.domain_logic.LaterWorkService
import software.medusa.codefarm.backend.domain_logic.RunService
import software.medusa.codefarm.backend.domain_logic.WorkService
import software.medusa.codefarm.backend.worker.agent.AgentLoop
import software.medusa.codefarm.backend.worker.agent.ChatMessage
import software.medusa.codefarm.backend.worker.agent.renderItems
import software.medusa.codefarm.backend.worker.github.CodeHost
import software.medusa.codefarm.backend.worker.workspace.Workspaces

/**
 * Answers a person's question about a submitted attempt: the implementer carries on from the
 * attempt's run, in answer mode, in the task's workspace, in a run of the inquiry's own.
 */
class InquiryJobHandler(
    private val work: WorkService,
    private val laterWork: LaterWorkService,
    private val runs: RunService,
    private val ci: CiService,
    private val loop: AgentLoop,
    workspaces: Workspaces,
    private val codeHost: CodeHost,
    private val limits: AttemptLimits = AttemptLimits(),
) {
  private val taskWorkspaces = TaskWorkspaces(work, workspaces, codeHost, limits)

  suspend fun handle(claim: JobClaim, job: WorkJob.InquiryJob) {
    val context =
        withContext(Dispatchers.IO) { laterWork.getInquiryContext(job.inquiryId) }
            ?: return withContext(Dispatchers.IO) { work.finishJob(claim) }
    val target =
        context.subject.copy(
            runId = context.runId,
            runWorkspaceGeneration = context.runWorkspaceGeneration,
        )
    val (workspace, reset) = taskWorkspaces.open(claim, target)
    val subjectItems =
        withContext(Dispatchers.IO) { runs.listItems(context.subject.runId) }.map { it.item }
    val inquiryItems = withContext(Dispatchers.IO) { runs.listItems(context.runId) }
    val note =
        if (reset && inquiryItems.isNotEmpty()) {
          WorkspaceNote(
              inquiryItems.size,
              "Your workspace was reset: the repositories were cloned again at the task's " +
                  "branch as last pushed.",
          )
        } else null
    val tools =
        ImplementerTools(
            claim,
            context.subject,
            workspace,
            codeHost,
            work,
            ci,
            limits,
            ImplementerMode.Answer,
        )
    val call =
        loop.run(claim, context.runId, { renderInquiry(context, subjectItems, it, note) }, tools)
    val answer = (call.arguments["answer"] as? JsonPrimitive)?.content.orEmpty()
    withContext(Dispatchers.IO) { laterWork.completeInquiry(claim, context.inquiryId, answer) }
  }
}

/** What the implementer is told when a person asks about its submitted attempt. */
fun inquiryBrief(context: InquiryContext): String = buildString {
  appendLine(
      "Your attempt was submitted as revision ${context.revisionNumber}" +
          (if (context.aiApproved) ", and the AI reviewer approved it" else "") +
          ". A person is reviewing it now, and asks you a question before deciding."
  )
  appendLine()
  appendLine(
      "Answer it with the answer tool, plainly and briefly. You may explore the workspace with " +
          "run and readFile to answer, but don't change the work: writing files, pushing and " +
          "submitting are off. If the question asks for a change, say what you'd change; the " +
          "person can ask for it in their review."
  )
  if (context.earlierInquiries.isNotEmpty()) {
    appendLine()
    appendLine("They asked before:")
    context.earlierInquiries.forEach {
      appendLine()
      appendLine("Question:")
      appendLine(quoted(it.question))
      appendLine("Answer:")
      appendLine(quoted(it.answer.orEmpty()))
    }
  }
  appendLine()
  appendLine("Their question:")
  appendLine()
  appendLine(quoted(context.question))
}

/**
 * The implementer's input in answer mode: its attempt as it went, the question, then the inquiry's
 * own run.
 */
fun renderInquiry(
    context: InquiryContext,
    subjectItems: List<RunItem>,
    items: List<RunItem>,
    note: WorkspaceNote?,
): List<ChatMessage> = buildList {
  add(ChatMessage("system", implementerPrompt))
  add(ChatMessage("user", taskBrief(context.subject)))
  addAll(renderItems(subjectItems))
  add(ChatMessage("user", inquiryBrief(context)))
  val split = note?.atIndex?.coerceIn(0, items.size) ?: items.size
  addAll(renderItems(items.take(split)))
  note?.let { add(ChatMessage("user", it.text)) }
  addAll(renderItems(items.drop(split)))
  if (items.lastOrNull() is RunItem.Message) {
    add(ChatMessage("user", "Reply by calling the answer tool."))
  }
}
