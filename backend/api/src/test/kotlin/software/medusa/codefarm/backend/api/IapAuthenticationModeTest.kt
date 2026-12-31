package software.medusa.codefarm.backend.api

import com.auth0.jwk.Jwk
import com.auth0.jwk.JwkProvider
import com.auth0.jwk.SigningKeyNotFoundException
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.install
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import org.slf4j.MDC
import software.medusa.codefarm.backend.core.inquiry.InquiryManager
import software.medusa.codefarm.backend.core.userEmailKey
import software.medusa.codefarm.backend.local_helpers.InMemoryTopic
import software.medusa.codefarm.backend.local_helpers.LocalPostgres

private const val audience = "/projects/1/global/backendServices/2"
private const val keyId = "key"

class IapAuthenticationModeTest {
  private val inquiryManager = InquiryManager(LocalPostgres.createDatabase())
  private val inquiryAsker = InquiryAsker(inquiryManager, InMemoryTopic())

  private val keyPair = generateKeyPair()

  private val jwkProvider = JwkProvider { requestedKeyId ->
    if (requestedKeyId != keyId) throw SigningKeyNotFoundException("No such key", null)
    jwk(keyPair.public as ECPublicKey)
  }

  private fun generateKeyPair(): KeyPair =
      KeyPairGenerator.getInstance("EC")
          .apply { initialize(ECGenParameterSpec("secp256r1")) }
          .generateKeyPair()

  private fun jwk(publicKey: ECPublicKey): Jwk =
      Jwk.fromValues(
          mapOf(
              "kid" to keyId,
              "kty" to "EC",
              "alg" to "ES256",
              "use" to "sig",
              "crv" to "P-256",
              "x" to coordinate(publicKey.w.affineX),
              "y" to coordinate(publicKey.w.affineY),
          ),
      )

  /** A P-256 coordinate as JWK writes it: 32 bytes, padded with zeros, in Base64. */
  private fun coordinate(value: BigInteger): String {
    val bytes = value.toByteArray().takeLast(32)
    val padded = ByteArray(32 - bytes.size) + bytes
    return Base64.getUrlEncoder().withoutPadding().encodeToString(padded)
  }

  private fun token(
      signingKeyPair: KeyPair = keyPair,
      tokenKeyId: String = keyId,
      tokenIssuer: String = iapIssuer,
      tokenAudience: String = audience,
      expiresAt: Instant = Instant.now().plusSeconds(600),
  ): String =
      JWT.create()
          .withKeyId(tokenKeyId)
          .withIssuer(tokenIssuer)
          .withAudience(tokenAudience)
          .withClaim("email", "someone@example.com")
          .withExpiresAt(expiresAt)
          .sign(Algorithm.ECDSA256(null, signingKeyPair.private as ECPrivateKey))

  /** The API, and a route answering whom it takes the user for, and whom its logs name. */
  private fun iapTest(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
    application {
      api(IapAuthenticationMode(audience, jwkProvider), inquiryManager, inquiryAsker)
      routing {
        authenticate {
          install(UserLogContext)
          get("/user") { call.respondText("${call.userPrincipal.email} ${MDC.get(userEmailKey)}") }
        }
      }
    }
    block()
  }

  private suspend fun ApplicationTestBuilder.getUser(token: String?): HttpResponse =
      client.get("/user") { if (token != null) header(iapTokenHeader, token) }

  @Test
  fun `takes the user from IAP's token`() = iapTest {
    val response = getUser(token())
    assertEquals(HttpStatusCode.OK, response.status)
    assertEquals("someone@example.com someone@example.com", response.bodyAsText())
  }

  @Test
  fun `refuses requests without a token IAP signed for the API`() = iapTest {
    val refusedTokens =
        mapOf(
            "none" to null,
            "not a token" to "token",
            "another's signature" to token(signingKeyPair = generateKeyPair()),
            "unknown key" to token(tokenKeyId = "another"),
            "another issuer" to token(tokenIssuer = "https://example.com"),
            "another audience" to token(tokenAudience = "/projects/1/global/backendServices/3"),
            "expired" to token(expiresAt = Instant.now().minusSeconds(600)),
        )

    for ((description, refusedToken) in refusedTokens) {
      val response = getUser(refusedToken)
      assertEquals(HttpStatusCode.Unauthorized, response.status, description)
      assertEquals(
          """{"error":{"code":"unauthenticated","message":"Nobody signed in."}}""",
          response.bodyAsText(),
          description,
      )
    }
  }

  @Test
  fun `needs a token for the API's methods, but not for health checks`() = iapTest {
    assertEquals(HttpStatusCode.OK, client.get("/healthz").status)
    assertEquals(HttpStatusCode.Unauthorized, sayHello(token = null).status)
    assertEquals(HttpStatusCode.OK, sayHello(token()).status)
  }

  private suspend fun ApplicationTestBuilder.sayHello(token: String?): HttpResponse =
      client.post("/api/sayHello") {
        if (token != null) header(iapTokenHeader, token)
        contentType(ContentType.Application.Json)
        setBody("""{"name":"Jakub"}""")
      }
}
