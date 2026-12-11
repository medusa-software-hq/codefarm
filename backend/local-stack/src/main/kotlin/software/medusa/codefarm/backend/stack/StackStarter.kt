package software.medusa.codefarm.backend.stack

import java.net.URI
import software.medusa.codefarm.backend.service.FixedCallerSource
import software.medusa.codefarm.backend.service.HttpWorkerWake
import software.medusa.codefarm.backend.service.ServiceHandle
import software.medusa.codefarm.backend.service.ServiceStarter
import software.medusa.codefarm.backend.service.localCaller
import software.medusa.codefarm.backend.worker.CodeHost
import software.medusa.codefarm.backend.worker.LlmSettings
import software.medusa.codefarm.backend.worker.WorkerSettings
import software.medusa.codefarm.backend.worker.WorkerStarter

/** The stack, running; closing it stops the service, then the worker and its sandboxes. */
interface StackHandle : AutoCloseable {
  val service: ServiceHandle
}

/** Stack starter. */
data object StackStarter {
  /**
   * Starts the worker, then the service on [servicePort] (0 for any free one), and on [apiPort] for
   * programs with API keys if it's given, both on the database
   * at [databaseUrl], as the cluster runs them: two of them, the service waking the worker over
   * HTTP, at the port the worker took. Nobody signs in, so the service names one fixed caller.
   * Tasks' sandboxes are [LocalSandboxes], which dial the worker over HTTP, as pods do, and their
   * repositories are at [codeHost].
   */
  fun start(
      databaseUrl: String,
      llm: LlmSettings,
      codeHost: CodeHost,
      servicePort: Int = 0,
      apiPort: Int? = null,
      workerSettings: WorkerSettings = WorkerSettings(),
  ): StackHandle {
    lateinit var sandboxes: LocalSandboxes
    val worker =
        WorkerStarter.start(
            port = 0,
            sandboxPort = 0,
            databaseUrl = databaseUrl,
            llm = llm,
            codeHost = codeHost,
            sandboxProvider = { port ->
              LocalSandboxes(URI.create("http://localhost:$port")).also { sandboxes = it }
            },
            settings = workerSettings,
        )

    val service = runCatching {
      ServiceStarter.start(
          port = servicePort,
          databaseUrl = databaseUrl,
          callerSource = FixedCallerSource(localCaller),
          workerWake = HttpWorkerWake(URI.create("http://localhost:${worker.port}")),
          apiPort = apiPort,
      )
    }
        .onFailure {
          worker.close()
          sandboxes.close()
        }
        .getOrThrow()

    return object : StackHandle {
      override val service = service

      override fun close() {
        service.close()
        worker.close()
        sandboxes.close()
      }
    }
  }
}
