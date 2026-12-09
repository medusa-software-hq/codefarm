package software.medusa.codefarm.origin.service

import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import jakarta.inject.Singleton

/** Where IAP names the account of the person it let through, as `accounts.google.com:<id>`. */
const val iapUserIdHeader = "x-goog-authenticated-user-id"

/** Where IAP names the email of the person it let through, as `accounts.google.com:<email>`. */
const val iapUserEmailHeader = "x-goog-authenticated-user-email"

private const val iapValuePrefix = "accounts.google.com:"

/**
 * Takes the caller from the headers IAP adds to each request it lets through. These are only as
 * trustworthy as IAP being on for the service's backend: without it, anyone could set them.
 */
@Singleton
@Requires(notEnv = [localEnvironment])
class IapCallerSource : CallerSource {
  override fun callerOf(request: HttpRequest<*>): Caller? {
    val subject = request.headers.get(iapUserIdHeader)?.removePrefix(iapValuePrefix)
    val email = request.headers.get(iapUserEmailHeader)?.removePrefix(iapValuePrefix)

    if (subject.isNullOrEmpty() || email.isNullOrEmpty()) return null

    return Caller(subject, email)
  }
}
