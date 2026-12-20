package software.medusa.codefarm.backend.worker.implementer

import java.nio.file.Files
import kotlin.io.path.readBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import software.medusa.codefarm.backend.domain_logic.AttemptContext
import software.medusa.codefarm.backend.domain_logic.JobClaim
import software.medusa.codefarm.backend.domain_logic.WorkService
import software.medusa.codefarm.backend.worker.github.CodeHost
import software.medusa.codefarm.backend.worker.workspace.Workspace
import software.medusa.codefarm.backend.worker.workspace.WorkspaceException
import software.medusa.codefarm.backend.worker.workspace.Workspaces
import software.medusa.codefarm.backend.worker.workspace.shellQuoted

/** Who the agent's commits are by. */
private const val commitEmail = "codefarm@medusa.software"

/**
 * A task's workspace, as a run finds it: the live one, or a new generation, with the task's
 * repositories brought in.
 */
internal class TaskWorkspaces(
    private val work: WorkService,
    private val workspaces: Workspaces,
    private val codeHost: CodeHost,
    private val limits: AttemptLimits,
) {
  /**
   * The workspace of [context]'s task, prepared for its run, and whether it's new to a run that
   * worked in another before.
   */
  suspend fun open(claim: JobClaim, context: AttemptContext): Pair<Workspace, Boolean> {
    val opened = openWorkspace(claim, context)
    prepare(opened.first, context)
    return opened
  }

  /** The task's workspace, and whether it's new to a run that worked in another before. */
  private suspend fun openWorkspace(
      claim: JobClaim,
      context: AttemptContext,
  ): Pair<Workspace, Boolean> {
    val live = context.workspace?.let { link -> workspaces.reopen(link)?.let { link to it } }
    if (live != null) {
      val (link, workspace) = live
      if (context.runWorkspaceGeneration != link.generation) {
        withContext(Dispatchers.IO) {
          work.recordWorkspace(claim, context.taskId, context.runId, link)
        }
      }
      return workspace to
          (context.runWorkspaceGeneration != null &&
              context.runWorkspaceGeneration != link.generation)
    }
    context.workspace?.let {
      withContext(Dispatchers.IO) { work.recordWorkspaceCollected(claim, context.taskId, it) }
    }
    val generation =
        withContext(Dispatchers.IO) { work.lastWorkspaceGeneration(context.taskId) } + 1
    val (link, workspace) = workspaces.create(context.taskId, generation)
    withContext(Dispatchers.IO) { work.recordWorkspace(claim, context.taskId, context.runId, link) }
    return workspace to (context.runWorkspaceGeneration != null)
  }

  /**
   * Brings each repository in, at `owner/name`, unless it's there, with the task's branch checked
   * out and `origin/HEAD` naming the default branch. The branch is as last pushed, or before that,
   * the default branch with the work of the tasks it builds on merged in.
   */
  private suspend fun prepare(workspace: Workspace, context: AttemptContext) {
    for (repository in context.repositories.map { it.name }) {
      val folder = shellQuoted(repository.value)
      val present = workspace.run("test -d $folder/.git", timeout = ImplementerTools.stepTimeout)
      if (present.exitCode == 0) continue

      val dependencies =
          context.dependencies.filter { repository in it.repositories }.map { it.branch }
      val bytes =
          withContext(Dispatchers.IO) {
            val file = Files.createTempFile("codefarm-", ".bundle")
            try {
              val bundled = codeHost.bundle(repository, listOf(context.branch) + dependencies, file)
              bundled to file.readBytes()
            } finally {
              Files.deleteIfExists(file)
            }
          }
      val (bundled, content) = bytes
      val pushed = context.branch in bundled.branches
      val inWorkspace =
          "${ImplementerTools.transferFolder}/${repository.value.replace('/', '-')}.bundle"
      workspace.writeFile(inWorkspace, content)
      val git = "git -C $folder"
      val cloned =
          workspace.run(
              listOf(
                      "git clone --quiet --branch " +
                          shellQuoted(if (pushed) context.branch else bundled.defaultBranch) +
                          " ${shellQuoted(inWorkspace)} $folder",
                      "$git checkout --quiet -B ${shellQuoted(context.branch)}",
                      "$git symbolic-ref refs/remotes/origin/HEAD " +
                          shellQuoted("refs/remotes/origin/${bundled.defaultBranch}"),
                      "$git config user.name Codefarm",
                      "$git config user.email $commitEmail",
                      "$git config commit.gpgsign false",
                      "$git remote set-url origin ${shellQuoted(codeHost.cloneUrl(repository))}",
                      "rm ${shellQuoted(inWorkspace)}",
                  )
                  .joinToString(" && "),
              timeout = limits.commandTimeout,
          )
      if (cloned.exitCode != 0) {
        throw WorkspaceException("Cloning `${repository.value}` failed: ${cloned.output}")
      }
      val merged = dependencies.filter { it in bundled.branches }
      if (!pushed && merged.isNotEmpty()) {
        workspace.run(
            "$git merge --quiet --no-edit " +
                merged.joinToString(" ") { shellQuoted("origin/$it") },
            timeout = limits.commandTimeout,
        )
      }
    }
  }

  /** The repositories where merging the work the task builds on conflicted, unresolved. */
  suspend fun conflicted(workspace: Workspace, context: AttemptContext) =
      context.repositories
          .map { it.name.value }
          .filter {
            workspace
                .run(
                    "git -C ${shellQuoted(it)} rev-parse -q --verify MERGE_HEAD",
                    timeout = ImplementerTools.stepTimeout,
                )
                .exitCode == 0
          }
}
