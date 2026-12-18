package software.medusa.codefarm.backend.web_api

import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.cacheControl
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.utils.io.writeStringUtf8
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/** How often a stream says it's alive, under the load balancer's idle timeout. */
private val keepAliveInterval = 20.seconds

/**
 * Answers with server-sent events, read with fetch streaming: a "changed" event on each of
 * [changes], after which the client reads again.
 */
suspend fun ApplicationCall.respondChanges(changes: Flow<Unit>) {
  response.cacheControl(CacheControl.NoCache(null))
  response.header("X-Accel-Buffering", "no")
  response.header(HttpHeaders.Connection, "keep-alive")
  val keepAlive = flow {
    while (true) {
      delay(keepAliveInterval)
      emit(": alive\n\n")
    }
  }
  respondBytesWriter(ContentType.Text.EventStream) {
    merge(changes.map { "event: changed\ndata: {}\n\n" }, keepAlive).collect {
      writeStringUtf8(it)
      flush()
    }
  }
}
