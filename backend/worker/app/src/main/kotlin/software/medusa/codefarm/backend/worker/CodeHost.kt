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

/**
 * Where tasks' repositories live, named `owner/name`. Only the worker reaches it, with its own
 * credentials: it brings a repository into a sandbox, and publishes the sandbox's work, as Git
 * bundles, so the sandbox never holds them.
 */
interface CodeHost {
  /** Where the repository is cloned from, as a person would clone it. */
  fun cloneUrl(repository: String): String

  /**
   * Writes the repository's [branch], or its default branch where there's no [branch] yet, as a
   * bundle to [target], and says which branch it wrote.
   */
  fun bundle(repository: String, branch: String, target: Path): String

  /**
   * Pushes the commit the [bundle]'s `HEAD` names to the repository's [branch], replacing what's
   * there, and opens a pull request from it to the default branch unless one is open. Answers the
   * pull request's URL.
   */
  fun publish(repository: String, bundle: Path, branch: String, title: String, body: String): String
}

/** Opens pull requests, or finds the one open from a branch. */
fun interface PullRequests {
  /** Answers the URL of the pull request from [head] to [base], opening it unless it's open. */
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

  override fun bundle(repository: String, branch: String, target: Path): String =
      withRepository(repository) { git ->
        val refs = remoteRefs(repository)
        val name =
            if (refs.containsKey("${Constants.R_HEADS}$branch")) branch
            else defaultBranchIn(repository, refs)
        val ref = "${Constants.R_HEADS}$name"

        git.fetch()
            .setRemote(remoteUrlOf(repository))
            .setCredentialsProvider(credentials())
            .setRefSpecs(RefSpec("+$ref:$ref"))
            .call()

        val writer = BundleWriter(git.repository)
        writer.include(ref, git.repository.resolve(ref))
        Files.newOutputStream(target).use { writer.writeBundle(NullProgressMonitor.INSTANCE, it) }
        name
      }

  override fun publish(
      repository: String,
      bundle: Path,
      branch: String,
      title: String,
      body: String,
  ): String {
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

/** Opens pull requests through GitHub's REST API. */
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
          return it["html_url"] as String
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
