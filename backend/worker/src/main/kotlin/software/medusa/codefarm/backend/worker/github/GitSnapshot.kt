package software.medusa.codefarm.backend.worker.github

import java.io.ByteArrayOutputStream
import java.nio.file.Path
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.revwalk.filter.RevFilter
import org.eclipse.jgit.treewalk.TreeWalk
import org.eclipse.jgit.treewalk.filter.PathFilter
import software.medusa.codefarm.backend.core.CommitHash

/** A fetched bare repository, read at [commit]; closing it deletes it. */
internal class GitSnapshot(
    private val git: Git,
    private val directory: Path,
    private val defaultRef: String,
    commit: CommitHash,
) : RepositorySnapshot {
  private val repository = git.repository

  private val head: RevCommit =
      RevWalk(repository).use { walk ->
        val id =
            ObjectId.fromString(commit.value).takeIf { repository.objectDatabase.has(it) }
                ?: throw CodeHostException(
                    "Commit ${commit.value} isn't on the task's branch any more"
                )
        walk.parseCommit(id)
      }

  override fun diff(): String {
    val base =
        RevWalk(repository).use { walk ->
          walk.revFilter = RevFilter.MERGE_BASE
          walk.markStart(walk.parseCommit(head))
          walk.markStart(walk.parseCommit(repository.resolve(defaultRef)))
          walk.next()
              ?: throw CodeHostException("The commit shares no history with the default branch")
        }
    val out = ByteArrayOutputStream()
    DiffFormatter(out).use { formatter ->
      formatter.setRepository(repository)
      formatter.format(base.tree, head.tree)
    }
    return out.toString(Charsets.UTF_8)
  }

  override fun readFile(path: String): String? =
      TreeWalk.forPath(repository, path.trim('/'), head.tree)?.use { walk ->
        if (walk.isSubtree) null else repository.open(walk.getObjectId(0)).bytes.decodeToString()
      }

  override fun listFiles(folder: String): List<String> =
      TreeWalk(repository).use { walk ->
        walk.addTree(head.tree)
        walk.isRecursive = true
        val prefix = folder.trim('/')
        if (prefix.isNotEmpty()) walk.filter = PathFilter.create(prefix)
        buildList { while (walk.next() && size < maxListed) add(walk.pathString) }
      }

  override fun close() {
    git.close()
    directory.toFile().deleteRecursively()
  }

  private companion object {
    const val maxListed = 2000
  }
}
