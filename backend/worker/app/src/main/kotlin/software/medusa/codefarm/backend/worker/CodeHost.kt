package software.medusa.codefarm.backend.worker

import io.micronaut.core.type.Argument
import io.micronaut.serde.ObjectMapper
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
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

/** Reaching the code host failed, as it says; the agent is told why. */
class CodeHostException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

/** What [CodeHost.bundle] wrote: the repository's default branch, and which others were there. */
data class Bundled(val defaultBranch: String, val branches: Set<String>)

/**
 * Where tasks' repositories live, named `owner/name`. Only the worker reaches it, with its own
 * credentials: it brings a repository into a sandbox, and takes the sandbox's work out, as Git
 * bundles, so the sandbox never holds them.
 */
interface CodeHost {
  /** Where the repository is cloned from, as a person would clone it. */
  fun cloneUrl(repository: String): String

  /**
   * Writes the repository's default branch, and those of [branches] that are there, as a bundle to
   * [target].
   */
  fun bundle(repository: String, branches: List<String>, target: Path): Bundled

  /**
   * Pushes the commit the [bundle]'s `HEAD` names to the repository's [branch], replacing what's
   * there.
   */
  fun push(repository: String, bundle: Path, branch: String)

  /**
   * Opens a pull request from the repository's [branch] to its default branch, or updates the one
   * open, with [title] and [body]. Answers its URL.
   */
  fun openPullRequest(repository: String, branch: String, title: String, body: String): String
}

/** Opens pull requests, or updates the one open from a branch. */
fun interface PullRequests {
  /**
   * Answers the URL of the pull request from [head] to [base], opening it, or giving the one open
   * [title] and [body].
   */
  fun open(repository: String, head: String, base: String, title: String, body: String): String
}

/**
 * A code host reached with Git, at the URLs [remoteUrlOf] gives, with [token] as the password if
 * there is one, opening pull requests through [pullRequests].
 */
class GitCodeHost(
    private val remoteUrlOf: (String) -> String,
    private val token: (() -> String)?,
    private val pullRequests: PullRequests,
) : CodeHost {
  override fun cloneUrl(repository: String) = remoteUrlOf(repository)

  override fun bundle(repository: String, branches: List<String>, target: Path): Bundled =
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

  override fun push(repository: String, bundle: Path, branch: String) {
    withRepository(repository) { git ->
      val ref = "${Constants.R_HEADS}$branch"
      git.fetch().setRemote(bundle.toString()).setRefSpecs(RefSpec("+HEAD:$ref")).call()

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
    }
  }

  override fun openPullRequest(
      repository: String,
      branch: String,
      title: String,
      body: String,
  ): String {
    val base = defaultBranchIn(repository, remoteRefs(repository))
    return pullRequests.open(repository, branch, base, title, body)
  }

  private fun remoteRefs(repository: String): Map<String, Ref> =
      gitCall(repository) {
        Git.lsRemoteRepository()
            .setRemote(remoteUrlOf(repository))
            .setCredentialsProvider(credentials())
            .callAsMap()
      }

  private fun defaultBranchIn(repository: String, refs: Map<String, Ref>): String {
    val head =
        refs[Constants.HEAD]?.takeIf { it.isSymbolic }
            ?: throw CodeHostException("`$repository` has no default branch")
    return head.target.name.removePrefix(Constants.R_HEADS)
  }

  /** Runs [block] on a bare repository of its own, deleted after, to work on [repository]. */
  private fun <T> withRepository(repository: String, block: (Git) -> T): T {
    val directory = Files.createTempDirectory("codefarm-git-")
    try {
      return gitCall(repository) {
        Git.init().setBare(true).setDirectory(directory.toFile()).call().use(block)
      }
    } finally {
      directory.toFile().deleteRecursively()
    }
  }

  private fun <T> gitCall(repository: String, block: () -> T): T =
      try {
        block()
      } catch (exception: GitAPIException) {
        throw CodeHostException("Git failed on `$repository`: ${exception.message}", exception)
      }

  private fun credentials(): CredentialsProvider? = token?.let {
    UsernamePasswordCredentialsProvider("x-access-token", it())
  }
}

private const val createdStatus = 201

private const val okStatus = 200

/** GitHub answers this when a pull request from the branch is open already. */
private const val unprocessableStatus = 422

private val apiTimeout = Duration.ofSeconds(30)

private val mapType = Argument.mapOf(String::class.java, Any::class.java)

private val listType = Argument.listOf(mapType)

/** GitHub's repositories, reached with the token [token] gives, asked for again on every use. */
fun gitHub(token: () -> String): CodeHost =
    GitCodeHost({ "https://github.com/$it.git" }, token, GitHubPullRequests(token))

/** Opens and updates pull requests through GitHub's REST API. */
class GitHubPullRequests(
    private val token: () -> String,
    private val apiUrl: URI = URI.create("https://api.github.com"),
    private val objectMapper: ObjectMapper = ObjectMapper.getDefault(),
) : PullRequests {
  private val httpClient = HttpClient.newBuilder().connectTimeout(apiTimeout).build()

  override fun open(
      repository: String,
      head: String,
      base: String,
      title: String,
      body: String,
  ): String {
    val created =
        call(
            "POST",
            "/repos/$repository/pulls",
            mapOf("title" to title, "head" to head, "base" to base, "body" to body),
        )
    if (created.statusCode() == createdStatus) return urlIn(created.body())

    if (created.statusCode() == unprocessableStatus) {
      val owner = repository.substringBefore('/')
      val query = URLEncoder.encode("$owner:$head", Charsets.UTF_8)
      val open = call("GET", "/repos/$repository/pulls?state=open&head=$query", null)
      if (open.statusCode() == okStatus) {
        objectMapper.readValue(open.body(), listType)?.firstOrNull()?.let {
          val updated =
              call(
                  "PATCH",
                  "/repos/$repository/pulls/${(it["number"] as Number).toLong()}",
                  mapOf("title" to title, "body" to body),
              )
          if (updated.statusCode() != okStatus) {
            throw CodeHostException(
                "GitHub refused to update the pull request (${updated.statusCode()}): " +
                    updated.body().decodeToString()
            )
          }
          return urlIn(updated.body())
        }
      }
    }

    throw CodeHostException(
        "GitHub refused the pull request (${created.statusCode()}): ${created.body().decodeToString()}"
    )
  }

  private fun urlIn(body: ByteArray): String =
      objectMapper.readValue(body, mapType)?.get("html_url") as? String
          ?: throw CodeHostException("GitHub didn't say where the pull request is")

  private fun call(method: String, path: String, body: Any?): HttpResponse<ByteArray> {
    val request =
        HttpRequest.newBuilder(apiUrl.resolve(path))
            .timeout(apiTimeout)
            .header("Authorization", "Bearer ${token()}")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .method(
                method,
                body?.let {
                  HttpRequest.BodyPublishers.ofByteArray(objectMapper.writeValueAsBytes(it))
                } ?: HttpRequest.BodyPublishers.noBody(),
            )
            .build()
    return try {
      httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray())
    } catch (exception: IOException) {
      throw CodeHostException("Reaching GitHub failed: ${exception.message}", exception)
    }
  }
}
