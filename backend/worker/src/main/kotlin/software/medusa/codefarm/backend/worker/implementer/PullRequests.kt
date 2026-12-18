package software.medusa.codefarm.backend.worker.implementer

import java.nio.file.Files
import kotlin.io.path.writeBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.RunItem
import software.medusa.codefarm.backend.domain_logic.AttemptContext
import software.medusa.codefarm.backend.domain_logic.JobClaim
import software.medusa.codefarm.backend.domain_logic.PullRequestContext
import software.medusa.codefarm.backend.domain_logic.WorkService
import software.medusa.codefarm.backend.worker.github.CodeHost
import software.medusa.codefarm.backend.worker.workspace.Workspace
import software.medusa.codefarm.backend.worker.workspace.shellQuoted

/**
 * The task's pull requests: the workspace has no Git credentials, so its commits leave as bundles,
 * and our own access pushes them and opens the pull requests, which are recorded at once.
 */
class PullRequests(
    private val claim: JobClaim,
    private val context: AttemptContext,
    private val workspace: Workspace,
    private val codeHost: CodeHost,
    private val work: WorkService,
    private val limits: AttemptLimits,
) {
  /** Each repository's pull request as recorded, updated as this job pushes. */
  private val byRepository =
      context.repositories
          .mapNotNull { repository -> repository.pullRequest?.let { repository.name to it } }
          .toMap()
          .toMutableMap()

  /** The last commit pushed to each pull request. */
  val pushed: Map<RepositoryName, CommitHash>
    get() =
        byRepository.mapNotNull { (name, pr) -> pr.lastPushedCommit?.let { name to it } }.toMap()

  suspend fun create(
      items: List<RunItem>,
      repository: RepositoryName,
      title: String,
      description: String,
  ): String {
    checkPushes(items)
    val commit = pushHead(repository)
    val number =
        withContext(Dispatchers.IO) {
          codeHost.openPullRequest(repository, context.branch, title, description)
        }
    record(repository, PullRequestContext(number, title, description, commit))
    return "Pushed ${commit.value} to `${context.branch}`; draft pull request #$number is open, " +
        "and CI runs on it."
  }

  suspend fun push(items: List<RunItem>, repository: RepositoryName): String {
    checkPushes(items)
    val pullRequest =
        byRepository[repository]
            ?: throw ToolException("Open a pull request in `${repository.value}` first")
    val commit = pushHead(repository)
    record(repository, pullRequest.copy(lastPushedCommit = commit))
    return "Pushed ${commit.value} to `${context.branch}`, updating pull request " +
        "#${pullRequest.number}; CI runs on it."
  }

  /** Why the attempt can't submit with what's checked out, if it can't. */
  suspend fun unpushed(): String? {
    for ((repository, pr) in byRepository) {
      val head =
          workspace.run(
              "git -C ${shellQuoted(repository.value)} rev-parse HEAD",
              timeout = ImplementerTools.stepTimeout,
          )
      if (head.exitCode == 0 && head.output.trim() != pr.lastPushedCommit?.value) {
        return "`${repository.value}` has commits that weren't pushed; push them, or check out " +
            "the pushed commit, first."
      }
    }
    return null
  }

  private fun checkPushes(items: List<RunItem>) {
    val pushes =
        items.filterIsInstance<RunItem.ToolCall>().count {
          it.tool == "push" || it.tool == "createPullRequest"
        }
    if (pushes > limits.maxPushes) {
      throw ToolException(
          "This attempt pushed ${limits.maxPushes} times, its limit. Stop trying: submit with " +
              "ignoreCi, and say in the summary what still fails and why."
      )
    }
  }

  private suspend fun record(repository: RepositoryName, pullRequest: PullRequestContext) {
    byRepository[repository] = pullRequest
    withContext(Dispatchers.IO) {
      work.recordPullRequest(claim, context.taskId, repository, pullRequest)
    }
  }

  /** Pushes the commit checked out in the repository to the task's branch, through a bundle. */
  private suspend fun pushHead(repository: RepositoryName): CommitHash {
    val folder = shellQuoted(repository.value)
    val changes =
        workspace.run("git -C $folder status --porcelain", timeout = ImplementerTools.stepTimeout)
    if (changes.exitCode != 0) throw ToolException("Reading the changes failed: ${changes.output}")
    if (changes.output.isNotBlank()) {
      throw ToolException("Commit or discard these changes first:\n${changes.output}")
    }
    val bundlePath = "${ImplementerTools.transferFolder}/push.bundle"
    val bundled =
        workspace.run(
            "mkdir -p ${ImplementerTools.transferFolder} && git -C $folder bundle create " +
                "--quiet \"${'$'}PWD/$bundlePath\" HEAD",
            timeout = limits.commandTimeout,
        )
    if (bundled.exitCode != 0) throw ToolException("Bundling the commit failed: ${bundled.output}")
    val bytes = workspace.readFile(bundlePath) ?: throw ToolException("The bundle wasn't written")
    return withContext(Dispatchers.IO) {
      val file = Files.createTempFile("codefarm-", ".bundle")
      try {
        file.writeBytes(bytes)
        codeHost.push(repository, file, context.branch)
      } finally {
        Files.deleteIfExists(file)
      }
    }
  }
}
