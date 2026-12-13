package software.medusa.codefarm.backend.service

import io.micronaut.http.client.HttpClient
import java.net.URI

/** The service on a free port, for a test class. */
class TestService : AutoCloseable {
  private val handle = ServiceStarter.start(port = 0)

  val client: HttpClient = HttpClient.create(URI.create("http://localhost:${handle.port}").toURL())

  override fun close() {
    client.close()
    handle.close()
  }
}
