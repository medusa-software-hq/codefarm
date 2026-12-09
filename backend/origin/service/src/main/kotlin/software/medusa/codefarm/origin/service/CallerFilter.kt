package software.medusa.codefarm.origin.service

import io.micronaut.core.annotation.Order
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ServerFilter

/** Which `CallerSource` the service trusts: `edge` on Cloud Run, `iap` in the shared cluster. */
const val callerSourceProperty = "codefarm.caller-source"

/** Before `LogContextFilter`, at the default order. */
private const val callerFilterOrder = -100

/**
 * Refuses API requests whose caller can't be told. What stands in front of the service always
 * vouches for one, so a request without one reached the service some other way, e.g. through a
 * misconfiguration. Runs before `LogContextFilter`, which logs the caller.
 */
@ServerFilter("/impl/api/**")
@Order(callerFilterOrder)
class CallerFilter(private val callerSource: CallerSource) {
  @RequestFilter
  fun requireCaller(request: HttpRequest<*>): HttpResponse<*>? {
    val caller =
        callerSource.callerOf(request) ?: return HttpResponse.status<Any>(HttpStatus.FORBIDDEN)

    request.setCaller(caller)

    return null
  }
}
