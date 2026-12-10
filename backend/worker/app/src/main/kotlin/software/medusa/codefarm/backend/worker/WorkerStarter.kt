package software.medusa.codefarm.backend.worker

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.FileStore
import software.medusa.codefarm.backend.storage.JobStore

/** The worker, running; closing it stops it, giving its jobs back. */
interface WorkerHandle : AutoCloseable {
  /** The port it answers its probes and wake-ups on. */
  val port: Int
}

private const val okStatus = 200

private const val acceptedStatus = 202

private const val methodNotAllowedStatus = 405

/** Worker starter. */
data object WorkerStarter {
  /**
   * Starts the worker, running the agent on the jobs in the database at [databaseUrl] and asking
   * the model as [llm] says, and answering on [port] (0 for any free one): `GET /healthz` for its
   * probes, and `POST /impl/worker/wake`, by which the service tells it there's a job.
   *
   * It doesn't migrate: the service brings the schema up to date as it starts. A worker that starts
   * first fails to look for jobs until it's woken again, which the service does with each job.
   */
  fun start(
      port: Int,
      databaseUrl: String,
      llm: LlmSettings,
      settings: WorkerSettings = WorkerSettings(),
  ): WorkerHandle {
    val dataSource = Database.connect(databaseUrl)
    val jobStore = JobStore(dataSource)
    val agent = Agent(jobStore, LlmClient(llm), Tools(FileStore(dataSource)), settings)
    val worker = Worker(jobStore, agent, settings)

    val server = runCatching {
      HttpServer.create(InetSocketAddress(port), 0).apply {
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
    }
        .onFailure { dataSource.close() }
        .getOrThrow()

    worker.start()
    server.start()

    return object : WorkerHandle {
      override val port = server.address.port

      override fun close() {
        server.stop(0)
        worker.stop()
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
