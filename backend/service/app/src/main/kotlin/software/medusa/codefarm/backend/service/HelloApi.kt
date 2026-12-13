package software.medusa.codefarm.backend.service

import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Query
import io.micronaut.serde.annotation.Serdeable

/** Whom to greet. */
@Serdeable data class SayHelloRequest(val name: String)

/** The service's greeting. */
@Serdeable data class SayHelloResponse(val message: String)

/**
 * The API is RPC: each method is a path of its own under `/api`, called with its arguments as a
 * JSON body, by `QUERY` if it only reads, or by `POST` if it changes anything.
 */
@Controller("/api")
class HelloApi {
  /** Greets [SayHelloRequest.name], to show the frontend reaches the service. */
  @Query("/sayHello")
  fun sayHello(@Body request: SayHelloRequest): SayHelloResponse =
      SayHelloResponse(message = "Hello, ${request.name}, from Codefarm gen2")
}
