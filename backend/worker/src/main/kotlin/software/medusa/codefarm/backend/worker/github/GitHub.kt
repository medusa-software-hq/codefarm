package software.medusa.codefarm.backend.worker.github

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.errors.GitAPIException
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.NullProgressMonitor
import org.eclipse.jgit.lib.Ref
import org.eclipse.jgit.transport.BundleWriter
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import software.medusa.codefarm.backend.core.CiState
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.domain_logic.CiReport

/** Reaching the code host failed, as it says; the agent is told why. */
class CodeHostException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** What [CodeHost.bundle] wrote: the repository's default branch, and which others were there. */
data class Bundled(val defaultBranch: String, val branches: Set<String>)

/**
 * Where tasks' repositories live. Only the worker reaches it, with its own credentials: it brings a
 * repository into a workspace, and takes the workspace's work out, as Git bundles, so the workspace
 * never holds them. Calls block: make them on the IO dispatcher.
 */
interface CodeHost {
  /** Where the repository is cloned from, as a person would clone it. */
  fun cloneUrl(repository: RepositoryName): String

  /** Writes the default branch, and those of [branches] that exist, as a bundle to [target]. */
  fun bundle(repository: RepositoryName, branches: List<String>, target: Path): Bundled

  /** Pushes the commit the bundle's `HEAD` names to [branch], replacing what's there. */
  fun push(repository: RepositoryName, bundle: Path, branch: String): CommitHash

  /**
   * Opens a draft pull request from [branch] to the default branch, or updates the one open, with
   * [title] and [body]; answers its number.
   */
  fun openPullRequest(repository: RepositoryName, branch: String, title: String, body: String): Int

  /** Takes the pull request out of draft, if it's a draft. */
  fun markReadyForReview(repository: RepositoryName, number: Int)

  /** The CI state of [commit], from its check runs and commit statuses. */
  fun ciState(repository: RepositoryName, commit: CommitHash): CiReport

  /** The repository at [commit], on [branch], to read as a reviewer would; close it after. */
  fun snapshot(repository: RepositoryName, branch: String, commit: CommitHash): RepositorySnapshot
}

/** A repository at one commit, read from Git, never from a workspace. */
interface RepositorySnapshot : AutoCloseable {
  /** What the commit changes since it left the default branch, as a unified diff. */
  fun diff(): String

  /** The file's text at the commit; null if there's no such file. */
  fun readFile(path: String): String?

  /** The paths of the files under [folder] at the commit, `""` for all. */
  fun listFiles(folder: String): List<String>
}

/** GitHub, reached with Git at [remoteUrlOf], and through its REST API at [apiUrl]. */
class GitHub(
    private val token: () -> String,
    private val apiUrl: String = "https://api.github.com",
    private val remoteUrlOf: (RepositoryName) -> String = { "https://github.com/${it.value}.git" },
) : CodeHost {
  private val client = HttpClient.newBuilder().connectTimeout(apiTimeout).build()

  override fun cloneUrl(repository: RepositoryName) = "https://github.com/${repository.value}.git"

  override fun bundle(repository: RepositoryName, branches: List<String>, target: Path): Bundled =
      withRepository(repository) { git ->
        val refs = remoteRefs(repository)
        val defaultBranch = defaultBranchIn(repository, refs)
        val present =
            branches.filter { refs.containsKey("${Constants.R_HEADS}$it") }.toSet() - defaultBranch
        val included = (listOf(defaultBranch) + present).map { "${Constants.R_HEADS}$it" }
        git.fetch()
            .setRemote(remoteUrlOf(repository))
            .setCredentialsProvider(credentials())
            .setRefSpecs(included.map { RefSpec("+$it:$it") })
            .call()
        val writer = BundleWriter(git.repository)
        included.forEach { writer.include(it, git.repository.resolve(it)) }
        Files.newOutputStream(target).use { writer.writeBundle(NullProgressMonitor.INSTANCE, it) }
        Bundled(defaultBranch, present)
      }

  override fun push(repository: RepositoryName, bundle: Path, branch: String): CommitHash =
      withRepository(repository) { git ->
        val ref = "${Constants.R_HEADS}$branch"
        git.fetch().setRemote(bundle.toString()).setRefSpecs(RefSpec("+HEAD:$ref")).call()
        val commit = git.repository.resolve(ref).name
        val update =
            git.push()
                .setRemote(remoteUrlOf(repository))
                .setCredentialsProvider(credentials())
                .setRefSpecs(RefSpec("+$ref:$ref"))
                .call()
                .flatMap { it.remoteUpdates }
                .single()
        if (update.status !in setOf(RemoteRefUpdate.Status.OK, RemoteRefUpdate.Status.UP_TO_DATE)) {
          throw CodeHostException(
              "Pushing to `$branch` failed: ${update.status}${update.message?.let { ", $it" } ?: ""}"
          )
        }
        CommitHash(commit)
      }

  override fun openPullRequest(
      repository: RepositoryName,
      branch: String,
      title: String,
      body: String,
  ): Int {
    val base = defaultBranchIn(repository, remoteRefs(repository))
    val owner = repository.value.substringBefore('/')
    val head = URLEncoder.encode("$owner:$branch", Charsets.UTF_8)
    val open = call("GET", "/repos/${repository.value}/pulls?state=open&head=$head", null)
    val existing =
        (open as? JsonArray)?.firstOrNull()?.jsonObject?.get("number")?.jsonPrimitive?.intOrNull
    if (existing != null) {
      call(
          "PATCH",
          "/repos/${repository.value}/pulls/$existing",
          buildJsonObject {
            put("title", JsonPrimitive(title))
            put("body", JsonPrimitive(body))
          },
      )
      return existing
    }
    val created =
        call(
            "POST",
            "/repos/${repository.value}/pulls",
            buildJsonObject {
              put("title", JsonPrimitive(title))
              put("body", JsonPrimitive(body))
              put("head", JsonPrimitive(branch))
              put("base", JsonPrimitive(base))
              put("draft", JsonPrimitive(true))
            },
        )
    return created.jsonObject["number"]?.jsonPrimitive?.intOrNull
        ?: throw CodeHostException("GitHub didn't say which pull request it opened")
  }

  override fun markReadyForReview(repository: RepositoryName, number: Int) {
    val pull = call("GET", "/repos/${repository.value}/pulls/$number", null).jsonObject
    if ((pull["draft"] as? JsonPrimitive)?.content != "true") return
    val id = pull.string("node_id") ?: throw CodeHostException("GitHub gave no pull request id")
    val answer =
        call(
                "POST",
                "/graphql",
                buildJsonObject {
                  put(
                      "query",
                      JsonPrimitive(
                          "mutation(${'$'}id: ID!) { markPullRequestReadyForReview(" +
                              "input: {pullRequestId: ${'$'}id}) { pullRequest { isDraft } } }"
                      ),
                  )
                  put("variables", buildJsonObject { put("id", JsonPrimitive(id)) })
                },
            )
            .jsonObject
    answer["errors"]?.let {
      throw CodeHostException(
          "GitHub refused to publish #$number: ${it.toString().take(loggedLength)}"
      )
    }
  }

  override fun ciState(repository: RepositoryName, commit: CommitHash): CiReport {
    val runs =
        call(
                "GET",
                "/repos/${repository.value}/commits/${commit.value}/check-runs?per_page=100",
                null,
            )
            .jsonObject["check_runs"]
            ?.jsonArray
            .orEmpty()
            .map { it.jsonObject }
            .map {
              Check(
                  name = it.string("name") ?: "check",
                  state =
                      if (it.string("status") != "completed") CiState.Pending
                      else if (it.string("conclusion") in failedConclusions) CiState.Failure
                      else CiState.Success,
                  url = it.string("html_url"),
              )
            }
    val statuses =
        call("GET", "/repos/${repository.value}/commits/${commit.value}/status", null)
            .jsonObject["statuses"]
            ?.jsonArray
            .orEmpty()
            .map { it.jsonObject }
            .map {
              Check(
                  name = it.string("context") ?: "status",
                  state =
                      when (it.string("state")) {
                        "success" -> CiState.Success
                        "pending" -> CiState.Pending
                        else -> CiState.Failure
                      },
                  url = it.string("target_url"),
              )
            }
    return reportOf(runs + statuses)
  }

  override fun snapshot(
      repository: RepositoryName,
      branch: String,
      commit: CommitHash,
  ): RepositorySnapshot {
    val directory = Files.createTempDirectory("codefarm-snapshot-")
    try {
      val git =
          gitCall(repository) { Git.init().setBare(true).setDirectory(directory.toFile()).call() }
      val defaultBranch = defaultBranchIn(repository, remoteRefs(repository))
      gitCall(repository) {
        git.fetch()
            .setRemote(remoteUrlOf(repository))
            .setCredentialsProvider(credentials())
            .setRefSpecs(
                listOf(defaultBranch, branch).distinct().map {
                  RefSpec("+${Constants.R_HEADS}$it:${Constants.R_HEADS}$it")
                }
            )
            .call()
      }
      return GitSnapshot(git, directory, "${Constants.R_HEADS}$defaultBranch", commit)
    } catch (e: CodeHostException) {
      directory.toFile().deleteRecursively()
      throw e
    }
  }

  private fun remoteRefs(repository: RepositoryName): Map<String, Ref> =
      gitCall(repository) {
        Git.lsRemoteRepository()
            .setRemote(remoteUrlOf(repository))
            .setCredentialsProvider(credentials())
            .callAsMap()
      }

  /** Runs [block] on a bare repository of its own, deleted after. */
  private fun <T> withRepository(repository: RepositoryName, block: (Git) -> T): T {
    val directory = Files.createTempDirectory("codefarm-git-")
    try {
      return gitCall(repository) {
        Git.init().setBare(true).setDirectory(directory.toFile()).call().use(block)
      }
    } finally {
      directory.toFile().deleteRecursively()
    }
  }

  private fun credentials(): CredentialsProvider =
      UsernamePasswordCredentialsProvider("x-access-token", token())

  private fun call(method: String, path: String, body: JsonElement?): JsonElement {
    val request =
        HttpRequest.newBuilder(URI.create(apiUrl.trimEnd('/') + path))
            .timeout(apiTimeout)
            .header("Authorization", "Bearer ${token()}")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .method(
                method,
                body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) }
                    ?: HttpRequest.BodyPublishers.noBody(),
            )
            .build()
    val response =
        try {
          client.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (e: IOException) {
          throw CodeHostException("Reaching GitHub failed: ${e.message}", e)
        }
    if (response.statusCode() / hundred != 2) {
      throw CodeHostException(
          "GitHub answered ${response.statusCode()} to $method $path: " +
              response.body().take(loggedLength)
      )
    }
    return Json.parseToJsonElement(response.body())
  }

  private companion object {
    val apiTimeout: Duration = Duration.ofSeconds(30)
    const val hundred = 100
    const val loggedLength = 500
    val failedConclusions =
        setOf("failure", "timed_out", "cancelled", "action_required", "startup_failure")
  }
}

/** One check of a commit, as GitHub reported it. */
data class Check(val name: String, val state: CiState, val url: String?)

/** A commit's state from its checks: failed if any failed, green if all passed; none is pending. */
fun reportOf(checks: List<Check>): CiReport {
  val state =
      when {
        checks.any { it.state == CiState.Failure } -> CiState.Failure
        checks.isEmpty() || checks.any { it.state == CiState.Pending } -> CiState.Pending
        else -> CiState.Success
      }
  val details = buildJsonObject {
    put(
        "checks",
        buildJsonArray {
          checks.forEach { check ->
            add(
                buildJsonObject {
                  put("name", JsonPrimitive(check.name))
                  put("state", JsonPrimitive(check.state.name.lowercase()))
                  check.url?.let { put("url", JsonPrimitive(it)) }
                }
            )
          }
        },
    )
  }
  return CiReport(state, details.toString())
}

private fun JsonObject.string(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull

private fun <T> gitCall(repository: RepositoryName, block: () -> T): T =
    try {
      block()
    } catch (e: GitAPIException) {
      throw CodeHostException("Git failed on `${repository.value}`: ${e.message}", e)
    }

private fun defaultBranchIn(repository: RepositoryName, refs: Map<String, Ref>): String {
  val head =
      refs[Constants.HEAD]?.takeIf { it.isSymbolic }
          ?: throw CodeHostException("`${repository.value}` has no default branch")
  return head.target.name.removePrefix(Constants.R_HEADS)
}
