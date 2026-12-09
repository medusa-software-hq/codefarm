package software.medusa.codefarm.origin.service

import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import jakarta.inject.Singleton

/**
 * Who the edge says Cloudflare Access signed in; only the edge may call the service on Cloud Run.
 */
const val callerSubjectHeader = "x-codefarm-caller-subject"

const val callerEmailHeader = "x-codefarm-caller-email"

/**
 * Takes the caller from the headers the Cloudflare Worker sets. Trusted only where nothing but the
 * Worker can reach the service, as on Cloud Run, whose IAM checks the Worker's ID token.
 */
@Singleton
@Requires(property = callerSourceProperty, value = "edge", defaultValue = "edge")
class EdgeCallerSource : CallerSource {
  override fun callerOf(request: HttpRequest<*>): Caller? {
    val subject = request.headers.get(callerSubjectHeader)
    val email = request.headers.get(callerEmailHeader)

    return if (subject != null && email != null) Caller(subject, email) else null
  }
}
