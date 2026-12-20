package software.medusa.codefarm.backend.worker

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.channel.JobBell
import software.medusa.codefarm.backend.domain_logic.Services
import software.medusa.codefarm.backend.worker.agent.AgentLoop
import software.medusa.codefarm.backend.worker.agent.ChatCompletionsModel
import software.medusa.codefarm.backend.worker.agent.ModelSettings
import software.medusa.codefarm.backend.worker.github.CodeHost
import software.medusa.codefarm.backend.worker.implementer.AttemptJobHandler
import software.medusa.codefarm.backend.worker.implementer.InquiryJobHandler
import software.medusa.codefarm.backend.worker.publisher.PublishJobHandler
import software.medusa.codefarm.backend.worker.reviewer.AiReviewJobHandler
import software.medusa.codefarm.backend.worker.workspace.Workspaces

/** What the worker reaches: the model, the workspaces and GitHub. */
class WorkerSettings(
    val model: ModelSettings,
    val workspaces: Workspaces,
    val codeHost: CodeHost,
    val dispatcher: DispatcherSettings = DispatcherSettings(),
)

/** The worker, running; closing it gives its jobs back and waits for it to stop. */
class WorkerHandle internal constructor(private val scope: CoroutineScope) : AutoCloseable {
  override fun close() {
    runBlocking {
      withTimeoutOrNull(stopTimeout) {
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
      }
    }
  }

  private companion object {
    val stopTimeout = 20.seconds
  }
}

/** Starts the dispatcher, with the handlers wired over [services], woken by [bell]. */
fun startWorker(services: Services, bell: JobBell, settings: WorkerSettings): WorkerHandle {
  val loop = AgentLoop(ChatCompletionsModel(settings.model), services.runs)
  val handlers =
      WorkHandlers(
          AttemptJobHandler(
              services.work,
              services.runs,
              services.ci,
              loop,
              settings.workspaces,
              settings.codeHost,
          ),
          AiReviewJobHandler(services.work, loop, settings.codeHost),
          InquiryJobHandler(
              services.work,
              services.laterWork,
              services.runs,
              services.ci,
              loop,
              settings.workspaces,
              settings.codeHost,
          ),
          PublishJobHandler(services.work, services.laterWork, settings.codeHost),
      )
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  scope.launch { Dispatcher(services.work, bell, handlers, settings.dispatcher).run() }
  LoggerFactory.getLogger(WorkerHandle::class.java).info("The worker started")
  return WorkerHandle(scope)
}
