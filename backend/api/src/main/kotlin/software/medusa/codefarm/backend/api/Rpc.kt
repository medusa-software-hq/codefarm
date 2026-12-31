package software.medusa.codefarm.backend.api

import io.ktor.http.BadContentTypeFormatException
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.ContentConvertException
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.isHandled
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The JSON of the API. */
val apiJson = Json { encodeDefaults = true }

@Serializable data class ApiErrorBody(val error: ApiError)

/** [code] is a stable string; [message] is for people. */
@Serializable data class ApiError(val code: String, val message: String)

suspend fun ApplicationCall.respondError(status: HttpStatusCode, code: String, message: String) =
    respond(status, ApiErrorBody(ApiError(code, message)))

/**
 * Reads the request, or refuses one that isn't JSON of this method's shape, giving null.
 *
 * Ktor documents only [ContentTransformationException], but its JSON plugin wraps all it catches in
 * [BadRequestException], even failures of our own, like a request that isn't [Serializable].
 */
suspend inline fun <reified Request : Any> ApplicationCall.receiveRequest(): Request? =
    try {
      receive<Request>()
    } catch (e: BadRequestException) {
      if (!e.isCallersFault) throw e.cause ?: e
      respondError(
          HttpStatusCode.BadRequest,
          "invalid_request",
          "The body isn't JSON of the shape this method takes.",
      )
      null
    } catch (_: ContentTransformationException) {
      respondError(
          HttpStatusCode.UnsupportedMediaType,
          "unsupported_media_type",
          "The body must be sent as application/json.",
      )
      null
    }

/** Whether what the caller sent caused it: a body or a `Content-Type` that can't be parsed. */
@PublishedApi
internal val BadRequestException.isCallersFault: Boolean
  get() = cause is ContentConvertException || cause is BadContentTypeFormatException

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
