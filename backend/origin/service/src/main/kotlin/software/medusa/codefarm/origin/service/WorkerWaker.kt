package software.medusa.codefarm.origin.service

import jakarta.inject.Provider
import jakarta.inject.Singleton
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger(WorkerWaker::class.java)

/** Where statuses stop meaning success, at redirects. */
private const val firstUnsuccessfulStatus = 300

private val wakeTimeout = Duration.ofSeconds(5)

/**
 * Tells the worker there's a job: in this process, if it runs one, or else at its URL. A worker
 * that misses it, e.g. while restarting, finds the job as it starts.
 */
@Singleton
class WorkerWaker(
    private val configuration: WorkerConfiguration,
    private val localWorker: Provider<Worker>,
    @param:io.micronaut.context.annotation.Value("\${$roleProperty}") private val role: String,
) {
  private val httpClient = HttpClient.newBuilder().connectTimeout(wakeTimeout).build()

  fun wake() {
    if (role != serviceRole) {
      localWorker.get().wake()
      return
    }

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
