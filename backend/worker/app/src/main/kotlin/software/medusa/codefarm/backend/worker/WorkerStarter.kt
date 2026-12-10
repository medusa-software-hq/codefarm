package software.medusa.codefarm.backend.worker

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import software.medusa.codefarm.backend.sandbox.SandboxApi
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.JobProgress
import software.medusa.codefarm.backend.storage.JobStore

/** The worker, running; closing it stops it, giving its jobs back. */
interface WorkerHandle : AutoCloseable {
  /** The port it answers its probes and wake-ups on. */
  val port: Int

  /** The port the sandboxes' daemons dial. */
  val sandboxPort: Int
}

private const val okStatus = 200

private const val acceptedStatus = 202

private const val methodNotAllowedStatus = 405

/** Worker starter. */
data object WorkerStarter {
  /**
   * Starts the worker, running the tasks' jobs in the database at [databaseUrl]: the agent's, each
   * in a sandbox of the job's own that [sandboxProvider] starts, asking the model as [llm] says,
   * and publishing, reaching the tasks' repositories at [codeHost]. Answers on [port] (0 for any
   * free one): `GET /healthz` for its probes, and `POST /impl/worker/wake`, by which the service
   * tells it there's a job. The sandboxes' daemons dial [sandboxPort] (0 for any free one), which
   * [sandboxProvider] is given, so the sandboxes are told where to dial.
   *
   * It doesn't migrate: the service brings the schema up to date as it starts. A worker that starts
   * first fails to look for jobs until it's woken again, which the service does with each job.
   */
  fun start(
      port: Int,
      sandboxPort: Int,
      databaseUrl: String,
      llm: LlmSettings,
      codeHost: CodeHost,
      sandboxProvider: (sandboxPort: Int) -> SandboxProvider,
      settings: WorkerSettings = WorkerSettings(),
  ): WorkerHandle {
    val dataSource = Database.connect(databaseUrl)

    val servers = mutableListOf<HttpServer>()
    val started = runCatching {
      val sandboxServer =
          HttpServer.create(InetSocketAddress(sandboxPort), 0).also { servers += it }
      val sandboxes = Sandboxes(sandboxProvider(sandboxServer.address.port))
      sandboxServer.apply {
        executor = Executors.newVirtualThreadPerTaskExecutor()
        createContext(SandboxApi.prefix, SandboxEndpoint(sandboxes))
      }

      val jobStore = JobStore(dataSource)
      val progress = JobProgress(dataSource)
      val agent = Agent(jobStore, progress, LlmClient(llm), sandboxes, codeHost, settings)
      val publisher = Publisher(jobStore, progress, codeHost, settings)
      val worker = Worker(jobStore, agent, publisher, settings)

      val server =
          HttpServer.create(InetSocketAddress(port), 0)
              .also { servers += it }
              .apply {
                executor = Executors.newVirtualThreadPerTaskExecutor()
                createContext("/healthz") { it.answer(okStatus, "ok") }
                createContext("/impl/worker/wake") { exchange ->
                  if (exchange.requestMethod != "POST") {
                    exchange.answer(methodNotAllowedStatus, "")
                  } else {
                    worker.wake()
                    exchange.answer(acceptedStatus, "")
                  }
                }
              }
      Triple(server, sandboxServer, worker)
    }
        .onFailure {
          servers.forEach { server -> runCatching { server.stop(0) } }
          dataSource.close()
        }
        .getOrThrow()
    val (server, sandboxServer, worker) = started

    worker.start()
    sandboxServer.start()
    server.start()

    return object : WorkerHandle {
      override val port = server.address.port

      override val sandboxPort = sandboxServer.address.port

      override fun close() {
        server.stop(0)
        worker.stop()
        sandboxServer.stop(0)
        dataSource.close()
      }
    }
  }
}

private fun HttpExchange.answer(status: Int, body: String) {
  val bytes = body.toByteArray()
  responseHeaders.add("Content-Type", "text/plain")
  sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
  responseBody.use { it.write(bytes) }
}
