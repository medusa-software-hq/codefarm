package software.medusa.codefarm.backend.web_api

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.isHandled
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The JSON of the API. */
val apiJson = Json { encodeDefaults = true }

@Serializable data class ApiErrorBody(val error: ApiError)

/** [code] is a stable string; [message] is for people. */
@Serializable data class ApiError(val code: String, val message: String)

suspend fun ApplicationCall.respondError(status: HttpStatusCode, code: String, message: String) =
    respond(status, ApiErrorBody(ApiError(code, message)))

/** A request that can't be read: not JSON, or not this method's shape. */
@Suppress("TooGenericExceptionCaught") // Ktor wraps what the deserializer throws in several ways
suspend inline fun <reified Request : Any> ApplicationCall.receiveRequest(): Request? =
    try {
      receive<Request>()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      respondError(
          HttpStatusCode.BadRequest,
          "invalid_request",
          e.message ?: "Not a valid request.",
      )
      null
    }

/**
 * Declares the method [name] at `POST /api/<name>`: its request, read from the JSON body, goes to
 * [handle], whose response is answered as JSON.
 */
inline fun <reified Request : Any, reified Response : Any> Route.rpc(
    name: String,
    crossinline handle: suspend (Request) -> Response,
) {
  post(name) {
    // Already refused
    if (call.isHandled) return@post
    val request = call.receiveRequest<Request>() ?: return@post
    call.respond(handle(request))
  }
}
