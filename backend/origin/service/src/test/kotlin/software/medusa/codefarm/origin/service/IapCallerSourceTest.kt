package software.medusa.codefarm.origin.service

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.ECKey
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.ECKeyGenerator
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import io.micronaut.http.HttpRequest
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IapCallerSourceTest {
  private val iapKey: ECKey = ECKeyGenerator(Curve.P_256).keyID("iap").generate()

  private val source =
      IapCallerSource("123", iapTokenProcessor(ImmutableJWKSet(JWKSet(iapKey.toPublicJWK()))))

  private fun token(
      key: ECKey = iapKey,
      issuer: String = "https://cloud.google.com/iap",
      audience: String = "/projects/123/global/backendServices/456",
      expiresAt: Date = Date(System.currentTimeMillis() + 60_000),
  ): String {
    val claims =
        JWTClaimsSet.Builder()
            .issuer(issuer)
            .audience(audience)
            .subject("accounts.google.com:42")
            .claim("email", "person@example.com")
            .issueTime(Date())
            .expirationTime(expiresAt)
            .build()

    return SignedJWT(JWSHeader.Builder(JWSAlgorithm.ES256).keyID(key.keyID).build(), claims)
        .apply { sign(ECDSASigner(key)) }
        .serialize()
  }

  private fun callerFor(token: String?) =
      source.callerOf(
          HttpRequest.GET<Any>("/impl/api/hello").apply {
            token?.let { header(iapAssertionHeader, it) }
          }
      )

  @Test
  fun `takes the caller from a token IAP signed`() {
    assertEquals(Caller("accounts.google.com:42", "person@example.com"), callerFor(token()))
  }

  @Test
  fun `refuses a request without a token`() {
    assertNull(callerFor(null))
  }

  @Test
  fun `refuses a token signed by another key`() {
    val otherKey = ECKeyGenerator(Curve.P_256).keyID("iap").generate()

    assertNull(callerFor(token(key = otherKey)))
  }

  @Test
  fun `refuses a token from another issuer`() {
    assertNull(callerFor(token(issuer = "https://example.com")))
  }

  @Test
  fun `refuses a token for another project's backend`() {
    assertNull(callerFor(token(audience = "/projects/999/global/backendServices/456")))
  }

  @Test
  fun `refuses an expired token`() {
    assertNull(callerFor(token(expiresAt = Date(System.currentTimeMillis() - 600_000))))
  }

  @Test
  fun `refuses what isn't a token`() {
    assertNull(callerFor("not-a-token"))
  }
}
