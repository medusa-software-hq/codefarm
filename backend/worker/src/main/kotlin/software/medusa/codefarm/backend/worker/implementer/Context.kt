package software.medusa.codefarm.backend.worker.implementer

import software.medusa.codefarm.backend.core.RunItem
import software.medusa.codefarm.backend.domain_logic.AttemptContext
import software.medusa.codefarm.backend.domain_logic.Rework
import software.medusa.codefarm.backend.worker.agent.ChatMessage
import software.medusa.codefarm.backend.worker.agent.renderItems

internal fun prompt(text: String) = text.trimIndent().replace(Regex("(?<!\n)\n(?!\n)"), " ")

/** What the implementer is told before every run. */
val implementerPrompt =
    prompt(
        """
        You are Codefarm, a software engineer working on a task on your own.

        You work in a workspace of the task's own: a Linux machine with Git, where the task's
        repositories are cloned, each at `owner/name` in your working folder, on the task's branch.
        `origin/HEAD` names each one's default branch, which the work goes to. The workspace keeps
        what you leave there across your attempts, but it may be reset, and you'll be told when.

        Use your tools to explore the code, change it, build and test it, and commit with Git. You
        can't push yourself: call createPullRequest to push a repository's commits and open a draft
        pull request, as early as you like, so CI runs on it, and push to update it. Then call
        waitForCi, and keep working until CI is green on every pull request.

        Make the change the task asks for, in the codebase's own style, and nothing more. When the
        work is done and CI is green, call submit with a summary of what you did. If CI can't get
        green for a reason outside the task (GitHub failing, someone else's change, a fix that would
        need a big unrelated change, or a repository with no CI), submit with ignoreCi and say why
        in the summary. The attempt ends only when submit is accepted.
        """
    )

/** The task, as the implementer reads it at the start of every attempt. */
fun taskBrief(context: AttemptContext): String = buildString {
  appendLine("# Task: ${context.title}")
  appendLine()
  appendLine(context.spec.trim())
  appendLine()
  appendLine("## Where the work goes")
  appendLine()
  appendLine("The task's branch is `${context.branch}`, in each of these repositories:")
  context.repositories.forEach { repository ->
    val pr = repository.pullRequest
    appendLine(
        "- `${repository.name.value}`" +
            if (pr == null) ", with no pull request yet"
            else ", with pull request #${pr.number}, \"${pr.title}\""
    )
  }
  if (context.dependencies.isNotEmpty()) {
    appendLine()
    appendLine("## Work it builds on")
    appendLine()
    appendLine(
        "These tasks were done first; their branches were merged into this task's branch when " +
            "the workspace was set up:"
    )
    context.dependencies.forEach { dependency ->
      appendLine(
          "- ${dependency.title}: `${dependency.branch}` in " +
              dependency.repositories.joinToString { "`${it.value}`" }
      )
    }
  }
  context.rework?.let { appendRework(it) }
}

private fun StringBuilder.appendRework(rework: Rework) {
  appendLine()
  appendLine("## The review of revision ${rework.revisionNumber}")
  appendLine()
  appendLine(
      "An earlier attempt at the task was submitted as revision ${rework.revisionNumber}, " +
          "with this summary:"
  )
  appendLine()
  appendLine(quoted(rework.summary))
  appendLine()
  if (rework.inquiries.any { it.answer != null }) {
    appendLine("The person reviewing it asked about it first:")
    appendLine()
    rework.inquiries
        .filter { it.answer != null }
        .forEach {
          appendLine("Question:")
          appendLine(quoted(it.question))
          appendLine("Answer:")
          appendLine(quoted(it.answer.orEmpty()))
          appendLine()
        }
  }
  appendLine(
      (if (rework.byPerson) "The person reviewing it" else "The AI reviewer") +
          " asked for changes:"
  )
  appendLine()
  appendLine(quoted(rework.feedback))
  appendLine()
  appendLine(
      "Its work is on the task's branch, as last pushed, with its pull requests open. Carry on " +
          "from there: make the changes asked for, push them, and submit again."
  )
}

/** [text] as a Markdown quote. */
internal fun quoted(text: String): String = text.trim().lines().joinToString("\n") { "> $it" }

/** A note about the workspace, to show at the point in the run where it became true. */
data class WorkspaceNote(val atIndex: Int, val text: String)

/**
 * The implementer's input: the prompt, the task, then the run's items. A [note] is shown where it
 * belongs; a run whose model answered without calling a tool is nudged on.
 */
fun renderAttempt(
    context: AttemptContext,
    items: List<RunItem>,
    notes: List<String>,
    note: WorkspaceNote?,
): List<ChatMessage> = buildList {
  add(ChatMessage("system", implementerPrompt))
  add(ChatMessage("user", taskBrief(context)))
  notes.forEach { add(ChatMessage("user", it)) }
  val split = note?.atIndex?.coerceIn(0, items.size) ?: items.size
  addAll(renderItems(items.take(split)))
  note?.let { add(ChatMessage("user", it.text)) }
  addAll(renderItems(items.drop(split)))
  if (items.lastOrNull() is RunItem.Message) {
    add(
        ChatMessage(
            "user",
            "Carry on by calling a tool. The attempt ends only when submit is accepted.",
        )
    )
  }
}
