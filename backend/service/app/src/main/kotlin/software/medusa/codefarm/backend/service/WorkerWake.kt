package software.medusa.codefarm.backend.service

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import org.slf4j.LoggerFactory

/**
 * Tells the worker there's a job, so it claims it at once rather than at its next hourly look. A
 * worker that misses it, e.g. while restarting, finds the job as it starts.
 */
fun interface WorkerWake {
  fun wake()
}

private val logger = LoggerFactory.getLogger(HttpWorkerWake::class.java)

private val wakeTimeout = Duration.ofSeconds(5)

/** Where statuses stop meaning success, at redirects. */
private const val firstUnsuccessfulStatus = 300

/** Wakes the worker at [workerUrl], e.g. `http://worker` in the cluster. */
class HttpWorkerWake(workerUrl: URI) : WorkerWake {
  private val wakeUrl = workerUrl.resolve("/impl/worker/wake")

  private val httpClient = HttpClient.newBuilder().connectTimeout(wakeTimeout).build()

  override fun wake() {
    val request =
        HttpRequest.newBuilder(wakeUrl)
            .timeout(wakeTimeout)
            .POST(HttpRequest.BodyPublishers.noBody())
            .build()

    // Nobody waits for it: the job is queued either way
    httpClient.sendAsync(request, HttpResponse.BodyHandlers.discarding()).whenComplete {
        response,
        exception ->
      if (exception != null || response.statusCode() >= firstUnsuccessfulStatus) {
        logger.warn("Waking the worker failed: {}", exception?.message ?: response.statusCode())
      }
    }
  }
}
