package software.medusa.codefarm.backend.worker

import java.io.IOException
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.storage.ChatMessage
import software.medusa.codefarm.backend.storage.ClaimedJob
import software.medusa.codefarm.backend.storage.JobStore
import software.medusa.codefarm.backend.storage.ToolCall

private val logger = LoggerFactory.getLogger(Agent::class.java)

/** How often the answer being written is saved, for the person to watch. */
private const val partialIntervalMillis = 300L

/**
 * Runs a task: opens its sandbox, brings its repositories in, then asks the model, runs the tools
 * it calls in the sandbox, and asks again until it answers without calling any. Saves each step as
 * it's done, so a job another worker takes over carries on from the last saved step, in the same
 * sandbox. Deletes the sandbox once the job is over.
 */
class Agent(
    private val jobStore: JobStore,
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
      if (jobStore.isOver(job)) sandboxes.delete(job.taskId)
    }
  }

  private fun runInSandbox(job: ClaimedJob, cancellation: Cancellation) {
    val task = jobStore.task(job)
    step(job, "Starting the sandbox")
    sandboxes.open(job.taskId, cancellation).use { sandbox ->
      val tools = Tools(job, task, sandbox, codeHost, jobStore, onStep = { step(job, it) })
      tools.prepare()
      step(job, null)

      val context =
          "The task works on ${task.repositories.joinToString { "`${it.name}`" }}, " +
              "on the branch `${task.branch}`."
      answer(job, tools, context, cancellation)
    }
  }

  private fun answer(job: ClaimedJob, tools: Tools, context: String, cancellation: Cancellation) {
    var steps = 0

    while (true) {
      cancellation.throwIfCancelled()
      val messages = jobStore.messages(job)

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
        jobStore.finish(job, "done")
        return
      }

      if (steps == settings.maxSteps) {
        jobStore.finish(job, "failed", "The agent took more than ${settings.maxSteps} steps")
        return
      }
      steps++

      val completion = complete(job, context, messages, cancellation)
      if (completion.content.isBlank() && completion.toolCalls.isEmpty()) {
        throw LlmFailedException("The model answered nothing")
      }
      save(job, completion.message)
    }
  }

  private fun complete(
      job: ClaimedJob,
      context: String,
      messages: List<ChatMessage>,
      cancellation: Cancellation,
  ): Completion {
    val written = StringBuilder()
    var savedAt = 0L

    return llmClient.complete(context, messages, toolDefinitions, cancellation) { piece ->
      written.append(piece)
      val now = System.currentTimeMillis()
      if (now - savedAt >= partialIntervalMillis) {
        savedAt = now
        if (!jobStore.setPartial(job, written.toString(), settings.lease)) cancellation.cancel()
      }
    }
  }

  private fun step(job: ClaimedJob, step: String?) {
    if (!jobStore.setStep(job, step, settings.lease)) throw CancelledException()
  }

  private fun save(job: ClaimedJob, message: ChatMessage) {
    if (!jobStore.append(job, message, settings.lease)) throw CancelledException()
  }

  private fun pendingCalls(messages: List<ChatMessage>): List<ToolCall> {
    val lastCalling = messages.indexOfLast { it.role == "assistant" && it.toolCalls != null }
    if (lastCalling == -1) return emptyList()

    val answered =
        messages.drop(lastCalling + 1).filter { it.role == "tool" }.mapNotNull { it.toolCallId }

    return messages[lastCalling].toolCalls.orEmpty().filter { it.id !in answered }
  }
}
