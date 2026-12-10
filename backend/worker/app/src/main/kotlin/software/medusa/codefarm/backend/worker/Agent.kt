package software.medusa.codefarm.backend.worker

import java.io.IOException
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.storage.ChatMessage
import software.medusa.codefarm.backend.storage.ClaimedJob
import software.medusa.codefarm.backend.storage.JobProgress
import software.medusa.codefarm.backend.storage.JobStore
import software.medusa.codefarm.backend.storage.TaskToRun
import software.medusa.codefarm.backend.storage.ToolCall

private val logger = LoggerFactory.getLogger(Agent::class.java)

/** How often the answer being written is saved, for the person to watch. */
private const val partialIntervalMillis = 300L

/**
 * Runs an agent on a job of a task, working on it or reviewing the work submitted: opens the job's
 * sandbox, brings the task's repositories in, then asks the model, runs the tools it calls in the
 * sandbox, and asks again until it answers without calling any, or concludes its review. Saves each
 * step as it's done, so a job another worker takes over carries on from the last saved step, in the
 * same sandbox. Deletes the sandbox once the job is over.
 */
class Agent(
    private val jobStore: JobStore,
    private val progress: JobProgress,
    private val llmClient: LlmClient,
    private val sandboxes: Sandboxes,
    private val codeHost: CodeHost,
    private val settings: WorkerSettings,
) {
  fun run(job: ClaimedJob, cancellation: Cancellation) {
    try {
      if (job.attempts > settings.maxAttempts) {
        jobStore.finish(
            job,
            "failed",
            "The run was started ${job.attempts - 1} times and never ended",
        )
        return
      }
      runInSandbox(job, cancellation)
    } catch (_: CancelledException) {
      logger.info("Job {} was stopped", job.id)
    } catch (exception: SandboxException) {
      logger.warn("The sandbox of job {} failed", job.id, exception)
      jobStore.finish(job, "failed", exception.message)
    } catch (exception: CodeHostException) {
      logger.warn("Reaching the code host failed in job {}", job.id, exception)
      jobStore.finish(job, "failed", exception.message)
    } catch (_: LlmNotConfiguredException) {
      jobStore.finish(job, "failed", "The worker has no API key configured")
    } catch (exception: LlmFailedException) {
      logger.warn("Asking the model failed in job {}", job.id, exception)
      jobStore.finish(job, "failed", "Asking the model failed")
    } catch (exception: IOException) {
      logger.warn("Reaching the model failed in job {}", job.id, exception)
      jobStore.finish(job, "failed", "Reaching the model failed")
    } finally {
      // Given back or taken over, it carries on in the same sandbox
      if (jobStore.isOver(job)) sandboxes.delete(job.id)
    }
  }

  private fun runInSandbox(job: ClaimedJob, cancellation: Cancellation) {
    val task = progress.task(job)
    step(job, "Starting the sandbox")
    sandboxes.open(job.id, cancellation).use { sandbox ->
      val tools = Tools(job, task, sandbox, codeHost, progress, onStep = { step(job, it) })
      tools.prepare()
      step(job, null)

      val conflicted = tools.conflicted()
      val context =
          contextOf(task) +
              conflicted.joinToString("") {
                " Merging their work into `$it` conflicted: resolve the conflicts and commit the " +
                    "merge before anything else."
              }
      val instructions = listOf(if (job.kind == "review") reviewPrompt else workPrompt, context)
      if (job.kind == "review" && progress.messages(job).isEmpty()) {
        save(job, ChatMessage("user", reviewBrief(task)))
      }
      answer(job, tools, instructions, cancellation)
    }
  }

  private fun answer(
      job: ClaimedJob,
      tools: Tools,
      instructions: List<String>,
      cancellation: Cancellation,
  ) {
    var steps = 0

    while (true) {
      cancellation.throwIfCancelled()
      val messages = progress.messages(job)
      if (job.kind == "review" && concluded(messages)) {
        jobStore.finish(job, "done")
        return
      }

      // Calls the model made that weren't answered yet, e.g. before the last worker stopped
      val pending = pendingCalls(messages)
      if (pending.isNotEmpty()) {
        for (call in pending) {
          cancellation.throwIfCancelled()
          val result = tools.call(call)
          save(job, ChatMessage("tool", result, toolCallId = call.id))
        }
        continue
      }

      val last = messages.lastOrNull()
      if (last?.role == "assistant") {
        // Answered already, before the last worker could end the job
        if (job.kind == "review") {
          jobStore.finish(job, "failed", "The review ended without approving or asking for changes")
        } else {
          jobStore.finish(job, "done")
        }
        return
      }

      if (steps == settings.maxSteps) {
        jobStore.finish(job, "failed", "The agent took more than ${settings.maxSteps} steps")
        return
      }
      steps++

      val completion = complete(job, instructions, messages, cancellation)
      if (completion.content.isBlank() && completion.toolCalls.isEmpty()) {
        throw LlmFailedException("The model answered nothing")
      }
      save(job, completion.message)
    }
  }

  private fun complete(
      job: ClaimedJob,
      instructions: List<String>,
      messages: List<ChatMessage>,
      cancellation: Cancellation,
  ): Completion {
    val written = StringBuilder()
    var savedAt = 0L

    return llmClient.complete(
        instructions,
        messages,
        toolDefinitionsFor(job.kind),
        cancellation,
    ) { piece ->
      written.append(piece)
      val now = System.currentTimeMillis()
      if (now - savedAt >= partialIntervalMillis) {
        savedAt = now
        if (!progress.setPartial(job, written.toString(), settings.lease)) cancellation.cancel()
      }
    }
  }

  private fun step(job: ClaimedJob, step: String?) {
    if (!progress.setStep(job, step, settings.lease)) throw CancelledException()
  }

  private fun save(job: ClaimedJob, message: ChatMessage) {
    if (!progress.append(job, message, settings.lease)) throw CancelledException()
  }

  /** Whether the reviewer approved the work or asked for changes, which ends its review. */
  private fun concluded(messages: List<ChatMessage>): Boolean {
    val answered = messages.mapNotNull { it.toolCallId }.toSet()
    return messages.any { message ->
      message.toolCalls.orEmpty().any {
        it.id in answered && it.function.name in setOf("approve", "request_changes")
      }
    }
  }

  private fun pendingCalls(messages: List<ChatMessage>): List<ToolCall> {
    val lastCalling = messages.indexOfLast { it.role == "assistant" && it.toolCalls != null }
    if (lastCalling == -1) return emptyList()

    val answered =
        messages.drop(lastCalling + 1).filter { it.role == "tool" }.mapNotNull { it.toolCallId }

    return messages[lastCalling].toolCalls.orEmpty().filter { it.id !in answered }
  }
}

/** Where the task works, and the work of others it builds on. */
private fun contextOf(task: TaskToRun): String = buildString {
  append("The task works on ${task.repositories.joinToString { "`${it.name}`" }}, ")
  append("on the branch `${task.branch}`.")
  if (task.dependencies.isNotEmpty()) {
    append(" It builds on the published work of the tasks it depends on, merged into its branch ")
    append("before its work started: ")
    append(task.dependencies.joinToString { "“${it.title}” (`${it.branch}`)" })
    append(". Their pull requests may not be merged yet, so the work shows theirs too.")
  }
}

/** What a reviewer is asked: the task, the feedback on it so far, and the work submitted. */
private fun reviewBrief(task: TaskToRun): String = buildString {
  append("Review the work submitted on this task.\n\n## The task\n\n${task.description}\n")
  for (feedback in task.feedback) append("\n## Feedback on it\n\n$feedback\n")
  append("\n## The work submitted\n")
  for (repository in task.repositories) {
    val title = repository.title ?: continue
    append("\n### `${repository.name}`: $title\n\n${repository.description.orEmpty()}\n")
  }
}
