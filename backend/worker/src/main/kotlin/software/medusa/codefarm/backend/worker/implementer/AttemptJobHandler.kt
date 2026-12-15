package software.medusa.codefarm.backend.worker.implementer

import java.nio.file.Files
import kotlin.io.path.readBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.service.AttemptContext
import software.medusa.codefarm.backend.service.CiService
import software.medusa.codefarm.backend.service.CompleteAttemptOutcome
import software.medusa.codefarm.backend.service.JobClaim
import software.medusa.codefarm.backend.service.RunService
import software.medusa.codefarm.backend.service.WorkService
import software.medusa.codefarm.backend.worker.agent.AgentLoop
import software.medusa.codefarm.backend.worker.github.CodeHost
import software.medusa.codefarm.backend.worker.workspace.Workspace
import software.medusa.codefarm.backend.worker.workspace.WorkspaceException
import software.medusa.codefarm.backend.worker.workspace.Workspaces
import software.medusa.codefarm.backend.worker.workspace.shellQuoted

/** Who the agent's commits are by. */
private const val commitEmail = "codefarm@medusa.software"

/**
 * Runs an attempt's implementer until submit is accepted, then submits it. Each try finds the
 * task's workspace, or makes a new generation, brings in what's missing, and carries on the run
 * from its saved items.
 */
class AttemptJobHandler(
    private val work: WorkService,
    private val runs: RunService,
    private val ci: CiService,
    private val loop: AgentLoop,
    private val workspaces: Workspaces,
    private val codeHost: CodeHost,
    private val limits: AttemptLimits = AttemptLimits(),
) {
  suspend fun handle(claim: JobClaim, job: WorkJob.AttemptJob) {
    val context =
        withContext(Dispatchers.IO) { work.getAttemptContext(job.attemptId) }
            ?: return withContext(Dispatchers.IO) { work.finishJob(claim) }
    val (workspace, reset) = openWorkspace(claim, context)
    prepare(workspace, context)
    val items = withContext(Dispatchers.IO) { runs.listItems(context.runId) }
    val note =
        if (reset && items.isNotEmpty()) {
          WorkspaceNote(
              items.size,
              "Your workspace was reset: what you left there is gone. The repositories were " +
                  "cloned again at the task's branch as last pushed; redo what wasn't pushed.",
          )
        } else null
    val conflicted = conflicted(workspace, context)
    val notes = conflicted.map {
      "Merging the work this task builds on into `${it}` conflicted: resolve the conflicts " +
          "and commit the merge before anything else."
    }
    val tools = ImplementerTools(claim, context, workspace, codeHost, work, ci, limits)
    val submit = loop.run(claim, context.runId, { renderAttempt(context, it, notes, note) }, tools)
    val summary = (submit.arguments["summary"] as? JsonPrimitive)?.content.orEmpty()
    val ignoreCi = (submit.arguments["ignoreCi"] as? JsonPrimitive)?.booleanOrNull ?: false
    when (
        val outcome =
            withContext(Dispatchers.IO) {
              work.completeAttempt(claim, context.attemptId, summary, ignoreCi)
            }
    ) {
      CompleteAttemptOutcome.Completed,
      CompleteAttemptOutcome.Gone -> logger.info("The attempt submitted")
      else -> error("The accepted submission was refused: $outcome")
    }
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
  private suspend fun conflicted(workspace: Workspace, context: AttemptContext) =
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

  private companion object {
    val logger = LoggerFactory.getLogger(AttemptJobHandler::class.java)
  }
}
