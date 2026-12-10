package software.medusa.codefarm.origin.service

import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton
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
fun interface WorkerWaker {
  fun wake()
}

/** Wakes the worker running in this process, as locally and in the tests. */
@Singleton
@Requires(property = roleProperty, notEquals = serviceRole)
class LocalWorkerWaker(private val worker: Worker) : WorkerWaker {
  override fun wake() = worker.wake()
}

private val logger = LoggerFactory.getLogger(HttpWorkerWaker::class.java)

private val wakeTimeout = Duration.ofSeconds(5)

/** Where statuses stop meaning success, at redirects. */
private const val firstUnsuccessfulStatus = 300

/** Wakes the worker at its URL, as the service does in the cluster; nothing without one. */
@Singleton
@Requires(property = roleProperty, value = serviceRole)
class HttpWorkerWaker(private val configuration: WorkerConfiguration) : WorkerWaker {
  private val httpClient = HttpClient.newBuilder().connectTimeout(wakeTimeout).build()

  override fun wake() {
    val url = configuration.url ?: return
    val request =
        HttpRequest.newBuilder(URI.create("${url.trimEnd('/')}/impl/worker/wake"))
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
