package software.medusa.codefarm.backend.service

import io.micronaut.http.client.HttpClient
import java.net.URI
import software.medusa.codefarm.backend.storage.TestDatabase

/**
 * The service on a database of its own, for a test class, with the API's port for programs too;
 * there's no worker for it to wake.
 */
class TestService(callerSource: CallerSource) : AutoCloseable {
  private val handle =
      ServiceStarter.start(
          port = 0,
          databaseUrl = TestDatabase.create(),
          callerSource = callerSource,
          workerWake = {},
          apiPort = 0,
      )

  val client: HttpClient = HttpClient.create(URI.create("http://localhost:${handle.port}").toURL())

  /** The API's port for programs, which take API keys. */
  val apiPort: Int = checkNotNull(handle.apiPort)

  /** A client of the API's port for programs. */
  val apiClient: HttpClient = HttpClient.create(URI.create("http://localhost:$apiPort").toURL())

  override fun close() {
    client.close()
    apiClient.close()
    handle.close()
  }
}
