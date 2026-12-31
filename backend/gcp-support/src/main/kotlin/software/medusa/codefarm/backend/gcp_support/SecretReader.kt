package software.medusa.codefarm.backend.gcp_support

import com.google.cloud.secretmanager.v1.SecretManagerServiceClient
import com.google.cloud.secretmanager.v1.SecretVersionName

/**
 * Reads the secrets that the project [projectId] keeps in Secret Manager, as the process' own
 * account.
 */
class SecretReader(private val projectId: String) {
  /** The latest version of the secret [secretId]. */
  fun read(secretId: String): String =
      SecretManagerServiceClient.create().use { client ->
        client
            .accessSecretVersion(SecretVersionName.of(projectId, secretId, "latest"))
            .payload
            .data
            .toStringUtf8()
            .trim()
      }
}
