package software.medusa.codefarm.backend.web_api

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import software.medusa.codefarm.backend.core.PersonId

/** The JSON of the API. */
val apiJson = Json {
  classDiscriminator = "type"
  encodeDefaults = true
}

/** What a method answers: its response, or an error a client can switch on by [code]. */
sealed interface ApiResult<out T> {
  data class Ok<T>(val response: T) : ApiResult<T>

  data class Error(val status: HttpStatusCode, val code: String, val message: String) :
      ApiResult<Nothing>
}

fun <T> ok(response: T): ApiResult<T> = ApiResult.Ok(response)

fun error(status: HttpStatusCode, code: String, message: String): ApiResult<Nothing> =
    ApiResult.Error(status, code, message)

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
    } catch (e: Exception) {
      respondError(
          HttpStatusCode.BadRequest,
          "invalid_request",
          e.message ?: "Not a valid request.",
      )
      null
    }

/**
 * Declares the method [name] at `POST /api/<name>`: its caller and its request, read from the JSON
 * body, go to [handle], which runs where it may block, as services do.
 */
inline fun <reified Request : Any, reified Response : Any> Route.rpc(
    name: String,
    crossinline handle: (PersonId, Request) -> ApiResult<Response>,
) {
  post(name) {
    // Already refused if null
    val caller = call.caller ?: return@post
    val request = call.receiveRequest<Request>() ?: return@post
    when (val result = withContext(Dispatchers.IO) { handle(caller, request) }) {
      is ApiResult.Ok -> call.respond(result.response)
      is ApiResult.Error -> call.respondError(result.status, result.code, result.message)
    }
  }
}
