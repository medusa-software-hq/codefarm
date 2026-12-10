package software.medusa.codefarm.backend.service

import io.micronaut.http.client.HttpClient
import java.net.URI
import software.medusa.codefarm.backend.storage.TestDatabase

/** The service on a database of its own, for a test class; there's no worker for it to wake. */
class TestService(callerSource: CallerSource) : AutoCloseable {
  private val handle =
      ServiceStarter.start(
          port = 0,
          databaseUrl = TestDatabase.create(),
          callerSource = callerSource,
          workerWake = {},
      )

  val client: HttpClient = HttpClient.create(URI.create("http://localhost:${handle.port}").toURL())

  override fun close() {
    client.close()
    handle.close()
  }
}
