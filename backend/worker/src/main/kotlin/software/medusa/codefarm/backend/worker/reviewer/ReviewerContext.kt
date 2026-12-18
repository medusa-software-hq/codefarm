package software.medusa.codefarm.backend.worker.reviewer

import software.medusa.codefarm.backend.core.RunItem
import software.medusa.codefarm.backend.domain_logic.AiReviewContext
import software.medusa.codefarm.backend.worker.agent.ChatMessage
import software.medusa.codefarm.backend.worker.agent.renderItems

/** What the AI reviewer is told before every round. */
val reviewerPrompt =
    """
    You are Codefarm's reviewer. Another agent worked on a task and submitted its work as draft
    pull requests; you look at it with fresh eyes before a person reviews it.

    You see what a person sees on a pull request: its title and description, its diff, and the
    files at the submitted commit. You can't run anything; CI did that, and you're told whether
    it passed. If the agent submitted without green CI, its summary says why: request changes
    unless the reason is convincing.

    Check that the work does what the task asks, correctly and completely, in the codebase's own
    style, and nothing more. Read the files around the change where it helps. Leave out matters
    of taste. End by calling verdict: approve if a person should review it now, or request
    changes with feedback the agent can act on.
    """
        .trimIndent()

/** The round's subject, as the reviewer reads it. */
fun reviewBrief(context: AiReviewContext): String = buildString {
  appendLine("# Task: ${context.title}")
  appendLine()
  appendLine(context.spec.trim())
  appendLine()
  appendLine("## Revision ${context.revisionNumber}, as submitted")
  appendLine()
  appendLine(if (context.ciPassed) "CI passed." else "CI had not passed when it was submitted.")
  appendLine()
  appendLine("The agent's summary:")
  appendLine()
  appendLine(context.summary.trim())
  context.repositories.forEach { repository ->
    appendLine()
    appendLine("## `${repository.name.value}` at ${repository.commit.value}")
    repository.pullRequest?.let {
      appendLine()
      appendLine("Pull request #${it.number}: ${it.title}")
      appendLine()
      appendLine(it.description.trim())
    }
  }
  if (context.earlierRounds.isNotEmpty()) {
    appendLine()
    appendLine("## Earlier rounds")
    context.earlierRounds.forEach {
      appendLine()
      appendLine("On revision ${it.revisionNumber}, changes were requested:")
      appendLine()
      appendLine(it.feedback.trim())
    }
  }
}

/** The reviewer's input: the prompt, the brief, then the run's items, nudged on after text. */
fun renderReview(context: AiReviewContext, items: List<RunItem>): List<ChatMessage> = buildList {
  add(ChatMessage("system", reviewerPrompt))
  add(ChatMessage("user", reviewBrief(context)))
  addAll(renderItems(items))
  if (items.lastOrNull() is RunItem.Message) {
    add(ChatMessage("user", "Carry on by calling a tool. The review ends with verdict."))
  }
}
