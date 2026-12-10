package software.medusa.codefarm.backend.worker

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId

/** A pull request [LocalCodeHost] was asked to open. */
data class OpenedPullRequest(
    val repository: String,
    val head: String,
    val base: String,
    val title: String,
    val body: String,
)

/**
 * Stands in for GitHub: bare repositories in a temporary directory, created with [create], and pull
 * requests that are only written down, in [pullRequests], each time they're opened or updated.
 */
class LocalCodeHost : AutoCloseable {
  private val root = Files.createTempDirectory("codefarm-code-host-")

  val pullRequests = ConcurrentLinkedQueue<OpenedPullRequest>()

  private fun directoryOf(repository: String): Path = root.resolve("$repository.git")

  val codeHost: CodeHost =
      GitCodeHost(
          { directoryOf(it).toUri().toString() },
          null,
          { repository, head, base, title, body ->
            // The one open from the branch, or a new one
            val opened =
                pullRequests.filter { it.repository == repository }.map { it.head }.distinct()
            val index = opened.indexOf(head).let { if (it == -1) opened.size else it }
            pullRequests += OpenedPullRequest(repository, head, base, title, body)
            "https://example.com/$repository/pull/${index + 1}"
          },
      )

  /** Creates a repository whose default branch, `main`, has one commit, of [files]. */
  fun create(repository: String, files: Map<String, String>) {
    val work = Files.createTempDirectory("codefarm-work-")
    try {
      Git.init().setInitialBranch("main").setDirectory(work.toFile()).call().use { git ->
        files.forEach { (path, content) ->
          Files.writeString(work.resolve(path).also { Files.createDirectories(it.parent) }, content)
        }
        git.add().addFilepattern(".").call()
        git.commit()
            .setMessage("Start")
            .setAuthor("Test", "test@example.com")
            .setCommitter("Test", "test@example.com")
            .setSign(false)
            .call()
      }
      Git.cloneRepository()
          .setBare(true)
          .setURI(work.toUri().toString())
          .setDirectory(directoryOf(repository).toFile())
          .call()
          .close()
    } finally {
      work.toFile().deleteRecursively()
    }
  }

  /** The commit [branch] of [repository] names, if it's there. */
  fun commitOf(repository: String, branch: String): ObjectId? =
      Git.open(directoryOf(repository).toFile()).use {
        it.repository.resolve("${Constants.R_HEADS}$branch")
      }

  /** The content of the file at [path] in [branch] of [repository]. */
  fun fileOf(repository: String, branch: String, path: String): String? =
      Git.open(directoryOf(repository).toFile()).use { git ->
        val commit = git.repository.resolve("${Constants.R_HEADS}$branch^{tree}") ?: return null
        org.eclipse.jgit.treewalk.TreeWalk.forPath(git.repository, path, commit)?.use { walk ->
          git.repository.open(walk.getObjectId(0)).bytes.decodeToString()
        }
      }

  override fun close() {
    root.toFile().deleteRecursively()
  }
}
