package software.medusa.codefarm.backend.worker.gke

import io.micronaut.core.type.Argument
import io.micronaut.serde.ObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.time.Duration
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import software.medusa.codefarm.backend.common.requiredEnv

/** Where Kubernetes mounts a pod's service account's token, and its cluster's CA. */
private val serviceAccountPath = Path.of("/var/run/secrets/kubernetes.io/serviceaccount")

private val requestTimeout = Duration.ofSeconds(30)

private val mapType = Argument.mapOf(String::class.java, Any::class.java)

/** What the API answered: its status, and its body as JSON, if it has one. */
data class KubernetesResponse(val status: Int, val body: Map<String, Any?>?)

/** Talks to the cluster's API, as the pod's own service account, with nothing but the JDK. */
class KubernetesClient(
    private val apiUrl: URI,
    private val token: () -> String,
    sslContext: SSLContext,
    private val objectMapper: ObjectMapper = ObjectMapper.getDefault(),
) {
  private val httpClient =
      HttpClient.newBuilder().sslContext(sslContext).connectTimeout(requestTimeout).build()

  fun get(path: String) = send("GET", path, null)

  fun post(path: String, body: Any) = send("POST", path, body)

  fun delete(path: String) = send("DELETE", path, null)

  private fun send(method: String, path: String, body: Any?): KubernetesResponse {
    val request =
        HttpRequest.newBuilder(apiUrl.resolve(path))
            .timeout(requestTimeout)
            .header("Authorization", "Bearer ${token()}")
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .method(
                method,
                body?.let {
                  HttpRequest.BodyPublishers.ofByteArray(objectMapper.writeValueAsBytes(it))
                } ?: HttpRequest.BodyPublishers.noBody(),
            )
            .build()
    val response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray())
    val json =
        response.body().takeIf { it.isNotEmpty() }?.let { objectMapper.readValue(it, mapType) }
    return KubernetesResponse(response.statusCode(), json)
  }

  companion object {
    /**
     * The client of a pod in the cluster: the API at the address Kubernetes gives every pod,
     * trusted by the cluster's CA, as the pod's service account, whose token is read again for each
     * request, as Kubernetes rotates it.
     */
    fun inCluster(): KubernetesClient {
      val host = requiredEnv("KUBERNETES_SERVICE_HOST")
      val port = requiredEnv("KUBERNETES_SERVICE_PORT")
      val tokenFile = serviceAccountPath.resolve("token")

      val certificates =
          Files.newInputStream(serviceAccountPath.resolve("ca.crt")).use {
            CertificateFactory.getInstance("X.509").generateCertificates(it)
          }
      val trustStore =
          KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            certificates.forEachIndexed { index, certificate ->
              setCertificateEntry("ca-$index", certificate)
            }
          }
      val trustManagers =
          TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
              .apply { init(trustStore) }
              .trustManagers
      val sslContext = SSLContext.getInstance("TLS").apply { init(null, trustManagers, null) }

      return KubernetesClient(
          URI.create("https://$host:$port"),
          { Files.readString(tokenFile).trim() },
          sslContext,
      )
    }
  }
}
