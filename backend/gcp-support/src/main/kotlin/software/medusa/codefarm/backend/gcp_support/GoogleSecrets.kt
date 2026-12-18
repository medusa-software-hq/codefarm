package software.medusa.codefarm.backend.gcp_support

import com.google.cloud.secretmanager.v1.SecretManagerServiceClient
import com.google.cloud.secretmanager.v1.SecretVersionName

/**
 * Reads the latest versions of a project's Secret Manager secrets, as the pod's Workload Identity,
 * through Google's client.
 */
class GoogleSecrets(private val projectId: String) {
  /** The latest version of the secret named [id]. */
  fun read(id: String): String =
      SecretManagerServiceClient.create().use { client ->
        client
            .accessSecretVersion(SecretVersionName.of(projectId, id, "latest"))
            .payload
            .data
            .toStringUtf8()
            .trim()
      }
}
