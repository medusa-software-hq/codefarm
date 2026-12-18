package software.medusa.codefarm.backend.service

import io.micronaut.core.annotation.Order
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn

/** Before `LogContextFilter`, at the default order. */
private const val callerFilterOrder = -100

/**
 * Refuses API requests whose caller can't be told. IAP always vouches for one, so a request without
 * one reached the service some other way, e.g. through a backend IAP isn't on for; at the API's
 * port, a request without a valid key. Runs before `LogContextFilter`, which logs the caller, off
 * the event loop, as telling a key's owner reads the database. Where programs find the API, and its
 * OpenAPI document, are open to anyone.
 */
@ServerFilter("$apiPath/**")
@Order(callerFilterOrder)
class CallerFilter(private val callerSource: CallerSource) {
  @RequestFilter
  @ExecuteOn(TaskExecutors.BLOCKING)
  fun requireCaller(request: HttpRequest<*>): HttpResponse<*>? {
    if (request.path in openPaths) return null

    val caller = callerSource.callerOf(request) ?: return callerSource.refusal()

    request.setCaller(caller)

    return null
  }
}
