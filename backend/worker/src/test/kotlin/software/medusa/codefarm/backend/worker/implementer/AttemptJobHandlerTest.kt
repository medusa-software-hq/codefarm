package software.medusa.codefarm.backend.worker.implementer

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import software.medusa.codefarm.backend.channel.InMemoryChannel
import software.medusa.codefarm.backend.channel.InMemoryJobBell
import software.medusa.codefarm.backend.core.CiState
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.RunItem
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.service.CreateTaskOutcome
import software.medusa.codefarm.backend.service.DumpCycleOutcome
import software.medusa.codefarm.backend.service.TaskAttemptFinishedState
import software.medusa.codefarm.backend.service.TaskForm
import software.medusa.codefarm.backend.service.createServices
import software.medusa.codefarm.backend.storage.TestDatabase
import software.medusa.codefarm.backend.worker.agent.AgentLoop
import software.medusa.codefarm.backend.worker.agent.ChatMessage
import software.medusa.codefarm.backend.worker.agent.Model
import software.medusa.codefarm.backend.worker.agent.ModelToolCall
import software.medusa.codefarm.backend.worker.agent.ModelTurn
import software.medusa.codefarm.backend.worker.agent.ToolSpec
import software.medusa.codefarm.backend.worker.github.Bundled
import software.medusa.codefarm.backend.worker.github.Check
import software.medusa.codefarm.backend.worker.github.CodeHost
import software.medusa.codefarm.backend.worker.github.GitHub
import software.medusa.codefarm.backend.worker.github.reportOf
import software.medusa.codefarm.backend.worker.workspace.LocalWorkspaces

class AttemptJobHandlerTest {
  private val channel = InMemoryChannel()
  private val services = createServices(TestDatabase.create(), channel, channel, InMemoryJobBell())
  private val person = services.persons.personOf("someone@example.com")
  private val repository = RepositoryName("medusa-software-hq/codefarm")
  private val remote: Path = Files.createTempDirectory("codefarm-remote-")
  private val workspaces = LocalWorkspaces(Files.createTempDirectory("codefarm-workspaces-"))

  init {
    services.repositories.addRepository(repository)
    git(remote, "init", "--quiet", "--bare", "--initial-branch=main")
    val seed = Files.createTempDirectory("codefarm-seed-")
    git(seed, "init", "--quiet", "--initial-branch=main")
    Files.writeString(seed.resolve("README.md"), "Hello\n")
    git(seed, "add", ".")
    git(
        seed,
        "-c",
        "user.name=Seed",
        "-c",
        "user.email=seed@example.com",
        "commit",
        "--quiet",
        "-m",
        "Seed",
    )
    git(seed, "push", "--quiet", remote.toString(), "main")
  }

  /** Bundles and pushes through Git to the local remote; pull requests and CI are faked. */
  private val codeHost =
      object : CodeHost {
        private val git = GitHub(token = { "unused" }, remoteUrlOf = { remote.toString() })
        val opened = mutableListOf<String>()

        override fun cloneUrl(repository: RepositoryName) = remote.toString()

        override fun bundle(
            repository: RepositoryName,
            branches: List<String>,
            target: Path,
        ): Bundled = git.bundle(repository, branches, target)

        override fun push(repository: RepositoryName, bundle: Path, branch: String): CommitHash =
            git.push(repository, bundle, branch)

        override fun openPullRequest(
            repository: RepositoryName,
            branch: String,
            title: String,
            body: String,
        ): Int {
          opened += title
          return 7
        }

        override fun ciState(repository: RepositoryName, commit: CommitHash) =
            reportOf(listOf(Check("build", CiState.Success, null)))
      }

  /** Plays a fixed script, one turn per call, whatever it's shown. */
  private class ScriptedModel(private val turns: List<ModelToolCall>) : Model {
    val seen = mutableListOf<List<ChatMessage>>()

    override suspend fun complete(messages: List<ChatMessage>, tools: List<ToolSpec>): ModelTurn {
      seen += messages
      return ModelTurn("Next step", null, listOf(turns[seen.size - 1]))
    }
  }

  @Test
  fun `an attempt commits, opens a pull request, waits for CI and submits`() = runBlocking {
    val cycle = services.cycles.summarizeCycles(person).single { it.state.isCurrent }.id
    assertIs<CreateTaskOutcome.Created>(
        services.tasks.createTask(
            person,
            cycle,
            TaskForm("Greet", "Add a greeting", listOf(repository)),
        )
    )
    services.cycles.runCycle(person, cycle)

    val model =
        ScriptedModel(
            listOf(
                ModelToolCall(
                    "run",
                    """{"command": "echo hi > hello.txt && git add . && git commit -qm Hi", """ +
                        """"directory": "medusa-software-hq/codefarm"}""",
                ),
                ModelToolCall("submit", """{"summary": "Too early"}"""),
                ModelToolCall(
                    "createPullRequest",
                    """{"repository": "medusa-software-hq/codefarm", "title": "Greet", """ +
                        """"description": "Adds a greeting"}""",
                ),
                ModelToolCall("waitForCi", "{}"),
                ModelToolCall("submit", """{"summary": "Added a greeting"}"""),
            )
        )
    val handler =
        AttemptJobHandler(
            services.work,
            services.runs,
            services.ci,
            AgentLoop(model, services.runs),
            workspaces,
            codeHost,
        )
    val claim = assertNotNull(services.work.claimJob(Duration.ofMinutes(2)))
    handler.handle(claim, assertIs<WorkJob.AttemptJob>(claim.job))

    val dump = assertIs<DumpCycleOutcome.Dumped>(services.cycles.dumpCycle(person, cycle)).dump
    val attempt = assertNotNull(dump.taskDumpById.values.single().executionDump).initialAttemptDump
    val revision = assertIs<TaskAttemptFinishedState>(attempt.state).revision
    assertEquals("Added a greeting", revision.summary)
    assertTrue(revision.ciPassed)
    val branch = dump.taskDumpById.values.single().definition.branch
    assertEquals(
        revision.commitByRepository.getValue(repository).value,
        git(remote, "rev-parse", branch).trim(),
    )
    assertEquals(listOf("Greet"), codeHost.opened)
    assertNull(services.work.claimJob(Duration.ofMinutes(2)), "the job finished")

    // The early submit was refused, as an ordinary output the model saw
    val outputs =
        services.runs
            .listItems(attempt.runId)
            .map { it.item }
            .filterIsInstance<RunItem.ToolOutput>()
    assertTrue((outputs[1].output as JsonPrimitive).content.startsWith("Error: nothing was pushed"))
    assertEquals("system", model.seen.first().first().role)
  }

  private fun git(directory: Path, vararg arguments: String): String {
    val process =
        ProcessBuilder(listOf("git") + arguments)
            .directory(directory.toFile())
            .redirectErrorStream(true)
            .start()
    val output = process.inputStream.readAllBytes().decodeToString()
    check(process.waitFor() == 0) { output }
    return output
  }
}
