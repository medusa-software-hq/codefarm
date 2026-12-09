package software.medusa.codefarm.origin.service

import com.nimbusds.jose.JOSEException
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.jwk.source.JWKSource
import com.nimbusds.jose.jwk.source.JWKSourceBuilder
import com.nimbusds.jose.proc.BadJOSEException
import com.nimbusds.jose.proc.JWSVerificationKeySelector
import com.nimbusds.jose.proc.SecurityContext
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier
import com.nimbusds.jwt.proc.DefaultJWTProcessor
import com.nimbusds.jwt.proc.JWTProcessor
import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Value
import io.micronaut.http.HttpRequest
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.net.URI
import java.text.ParseException
import org.slf4j.LoggerFactory

/** Where IAP puts the token it signs for each request it lets through. */
const val iapAssertionHeader = "x-goog-iap-jwt-assertion"

private const val iapIssuer = "https://cloud.google.com/iap"

/** The keys IAP signs its tokens with, which Google rotates. */
private val iapKeysUrl = URI("https://www.gstatic.com/iap/verify/public_key-jwk").toURL()

private val logger = LoggerFactory.getLogger(IapCallerSource::class.java)

/**
 * Takes the caller from the token IAP signs, as the shared Gateway's load balancer passes it on.
 * The token is checked to come from IAP in front of one of the platform project's backend services,
 * since GKE names the backend service itself.
 */
@Singleton
@Requires(property = callerSourceProperty, value = "iap")
class IapCallerSource(projectNumber: String, private val processor: JWTProcessor<SecurityContext>) :
    CallerSource {
  @Inject
  constructor(
      @Value("\${codefarm.iap.project-number}") projectNumber: String
  ) : this(projectNumber, iapTokenProcessor())

  private val audiencePrefix = "/projects/$projectNumber/global/backendServices/"

  override fun callerOf(request: HttpRequest<*>): Caller? {
    val token = request.headers.get(iapAssertionHeader) ?: return null

    val claims =
        try {
          processor.process(token, null)
        } catch (exception: ParseException) {
          logger.warn("Refused an IAP token that doesn't parse", exception)
          return null
        } catch (exception: BadJOSEException) {
          logger.warn("Refused an IAP token that doesn't verify", exception)
          return null
        } catch (exception: JOSEException) {
          logger.warn("Couldn't verify an IAP token", exception)
          return null
        }

    if (claims.audience.none { it.startsWith(audiencePrefix) }) {
      logger.warn("Refused an IAP token for {}", claims.audience)
      return null
    }

    val email = claims.getStringClaim("email") ?: return null

    return Caller(claims.subject, email)
  }
}

/**
 * Checks a token's signature against the keys, IAP's by default, its issuer, and that it hasn't
 * expired.
 */
fun iapTokenProcessor(
    keys: JWKSource<SecurityContext> = JWKSourceBuilder.create<SecurityContext>(iapKeysUrl).build()
): JWTProcessor<SecurityContext> =
    DefaultJWTProcessor<SecurityContext>().apply {
      jwsKeySelector = JWSVerificationKeySelector(JWSAlgorithm.ES256, keys)
      jwtClaimsSetVerifier =
          DefaultJWTClaimsVerifier(
              JWTClaimsSet.Builder().issuer(iapIssuer).build(),
              setOf("sub", "email", "aud", "exp", "iat"),
          )
    }
