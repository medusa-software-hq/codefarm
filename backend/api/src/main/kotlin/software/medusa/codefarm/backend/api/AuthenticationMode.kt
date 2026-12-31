package software.medusa.codefarm.backend.api

import com.auth0.jwk.JwkProvider
import com.auth0.jwk.JwkProviderBuilder
import io.ktor.http.HttpStatusCode
import io.ktor.http.auth.HttpAuthHeader
import io.ktor.server.auth.AuthenticationConfig
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.request.header
import java.net.URI

/** How the API tells who made a request, giving each its [UserPrincipal]. */
sealed class AuthenticationMode {
  abstract fun AuthenticationConfig.setup()
}

/** Takes everyone for one user, for local development, where there is no IAP. */
data class FixedAuthenticationMode(val userEmail: String) : AuthenticationMode() {
  override fun AuthenticationConfig.setup() {
    provider { authenticate { context -> context.principal(UserPrincipal(userEmail)) } }
  }
}

/** The header IAP puts its signed token in, on each request it lets through. */
const val iapTokenHeader = "X-Goog-IAP-JWT-Assertion"

/** Who issues IAP's tokens, as they name it. */
const val iapIssuer = "https://cloud.google.com/iap"

/** How far IAP's clock may be from ours, as Google advises. */
private const val iapClockSkewSeconds = 30L

/**
 * Trusts the token IAP signs for each request it lets through, so a request that didn't pass IAP
 * can't claim to be someone's.
 *
 * [audience] is the backend service IAP guards, by its project's number and its own ID, like
 * `/projects/1/global/backendServices/2`: a token for another one isn't for us.
 */
data class IapAuthenticationMode(
    val audience: String,
    val jwkProvider: JwkProvider = googleJwkProvider(),
) : AuthenticationMode() {
  override fun AuthenticationConfig.setup() {
    jwt {
      authHeader { call ->
        call.request.header(iapTokenHeader)?.let { token -> HttpAuthHeader.Single("Bearer", token) }
      }
      verifier(jwkProvider, iapIssuer) {
        withAudience(audience)
        acceptLeeway(iapClockSkewSeconds)
      }
      validate { credential -> credential["email"]?.let { email -> UserPrincipal(email) } }
      challenge { _, _ ->
        call.respondError(HttpStatusCode.Unauthorized, "unauthenticated", "Nobody signed in.")
      }
    }
  }

  companion object {
    /** The keys IAP signs with, fetched when first needed and cached, as Google rotates them. */
    private fun googleJwkProvider(): JwkProvider =
        JwkProviderBuilder(URI("https://www.gstatic.com/iap/verify/public_key-jwk").toURL()).build()
  }
}
