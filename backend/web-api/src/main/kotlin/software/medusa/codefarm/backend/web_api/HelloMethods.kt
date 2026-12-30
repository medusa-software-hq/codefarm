package software.medusa.codefarm.backend.web_api

import io.ktor.server.routing.Route
import kotlinx.serialization.Serializable

/** Whom to greet. */
@Serializable data class SayHelloRequest(val name: String)

/** The service's greeting. */
@Serializable data class SayHelloResponse(val message: String)

/** Greets, to show the frontend reaches the service. */
fun Route.helloMethods() {
  rpc<SayHelloRequest, SayHelloResponse>("sayHello") { request ->
    SayHelloResponse(message = "Hello, ${request.name}, from Codefarm gen3")
  }
}
