package software.medusa.codefarm.backend.service

import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.serde.annotation.Serdeable

/** The service's greeting. */
@Serdeable data class Hello(val message: String)

/** Greets whoever asks, to show the frontend reaches the service. */
@Controller("/impl/api/hello")
class HelloController {
  @Get fun hello(): Hello = Hello(message = "Hello from Codefarm gen2")
}
