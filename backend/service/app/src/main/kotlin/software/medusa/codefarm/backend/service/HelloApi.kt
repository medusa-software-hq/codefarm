package software.medusa.codefarm.backend.service

import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.serde.annotation.Serdeable

/** Whom to greet. */
@Serdeable data class SayHelloRequest(val name: String)

/** The service's greeting. */
@Serdeable data class SayHelloResponse(val message: String)

/**
 * The API is RPC: each method is a path of its own under `/api`, called by `POST` with its
 * arguments as a JSON body; `QUERY` would suit methods that only read, but the load balancer
 * doesn't pass it on.
 */
@Controller("/api")
class HelloApi {
  /** Greets [SayHelloRequest.name], to show the frontend reaches the service. */
  @Post("/sayHello")
  fun sayHello(@Body request: SayHelloRequest): SayHelloResponse =
      SayHelloResponse(message = "Hello, ${request.name}, from Codefarm gen2")
}
