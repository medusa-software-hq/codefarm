package software.medusa.codefarm.backend.worker.gke

import java.net.URI
import java.time.Duration
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.worker.SandboxException
import software.medusa.codefarm.backend.worker.SandboxProvider

private val logger = LoggerFactory.getLogger(PodSandboxes::class.java)

private const val okStatus = 200

private const val createdStatus = 201

private const val notFoundStatus = 404

private const val conflictStatus = 409

private const val tokenVariable = "CODEFARM_SANDBOX_TOKEN"

/** How long a pod of the same name may take to go, before one is started in its place. */
private val replaceTimeout = Duration.ofMinutes(2)

private val replaceStep = Duration.ofSeconds(2)

/**
 * The longest a sandbox lives, even if the worker never deletes it, e.g. as the task was deleted
 * while no worker ran it.
 */
private val maxLifetime = Duration.ofHours(6)

/**
 * Tasks' sandboxes as pods in [namespace], one each, running [image] under GKE Sandbox's gVisor
 * runtime, on nodes of their own: the pod holds no credentials, neither the cluster's nor Google
 * Cloud's, only the token its daemon dials the worker at [workerUrl] with.
 */
class PodSandboxes(
    private val client: KubernetesClient,
    private val namespace: String,
    private val image: String,
    private val workerUrl: URI,
) : SandboxProvider {
  private val podsPath = "/api/v1/namespaces/$namespace/pods"

  override fun tokenOf(name: String): String? {
    val response = client.get("$podsPath/$name")
    if (response.status == notFoundStatus) return null
    val pod = response.body.takeIf { response.status == okStatus } ?: throw failure(response)

    val phase = pod.path("status", "phase") as? String
    val deleting = pod.path("metadata", "deletionTimestamp") != null
    if (deleting || phase in setOf("Succeeded", "Failed")) {
      logger.info("Sandbox {} ended ({}); starting another", name, phase)
      delete(name)
      return null
    }

    @Suppress("UNCHECKED_CAST")
    val containers = pod.path("spec", "containers") as? List<Map<String, Any?>>
    @Suppress("UNCHECKED_CAST")
    val env = containers?.firstOrNull()?.get("env") as? List<Map<String, Any?>>
    return env?.firstOrNull { it["name"] == tokenVariable }?.get("value") as? String
  }

  override fun start(name: String, token: String) {
    val deadline = System.nanoTime() + replaceTimeout.toNanos()
    while (true) {
      val response = client.post(podsPath, podOf(name, token))
      when {
        response.status == createdStatus -> return
        // The pod it replaces is still going
        response.status == conflictStatus && System.nanoTime() < deadline ->
            Thread.sleep(replaceStep)
        else -> throw failure(response)
      }
    }
  }

  override fun delete(name: String) {
    val response = client.delete("$podsPath/$name?gracePeriodSeconds=0")
    if (response.status != okStatus && response.status != notFoundStatus) throw failure(response)
  }

  private fun podOf(name: String, token: String) =
      mapOf(
          "apiVersion" to "v1",
          "kind" to "Pod",
          "metadata" to mapOf("name" to name, "labels" to mapOf("app" to "sandbox")),
          "spec" to
              mapOf(
                  // GKE Sandbox: the pod's own kernel, on the nodes that run it
                  "runtimeClassName" to "gvisor",
                  "restartPolicy" to "Never",
                  "automountServiceAccountToken" to false,
                  "enableServiceLinks" to false,
                  "activeDeadlineSeconds" to maxLifetime.toSeconds(),
                  "terminationGracePeriodSeconds" to 0,
                  "containers" to
                      listOf(
                          mapOf(
                              "name" to "sandbox",
                              "image" to image,
                              "env" to
                                  listOf(
                                      mapOf(
                                          "name" to "CODEFARM_WORKER_URL",
                                          "value" to workerUrl.toString(),
                                      ),
                                      mapOf("name" to tokenVariable, "value" to token),
                                  ),
                              "resources" to
                                  mapOf(
                                      "requests" to mapOf("cpu" to "250m", "memory" to "1Gi"),
                                      "limits" to mapOf("memory" to "3Gi"),
                                  ),
                          )
                      ),
              ),
      )

  private fun failure(response: KubernetesResponse) =
      SandboxException(
          "The cluster refused the sandbox (${response.status}): " +
              (response.body?.get("message") ?: "no message")
      )
}

private fun Map<String, Any?>.path(vararg keys: String): Any? =
    keys.fold(this as Any?) { value, key -> (value as? Map<*, *>)?.get(key) }
