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
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.Feedback
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.RunId
import software.medusa.codefarm.backend.core.RunItem
import software.medusa.codefarm.backend.core.TaskAttemptId
import software.medusa.codefarm.backend.core.Verdict
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.domain_logic.AskInquiryOutcome
import software.medusa.codefarm.backend.domain_logic.CreateTaskOutcome
import software.medusa.codefarm.backend.domain_logic.DumpCycleOutcome
import software.medusa.codefarm.backend.domain_logic.InquiryAnsweredState
import software.medusa.codefarm.backend.domain_logic.JobClaim
import software.medusa.codefarm.backend.domain_logic.ReviewRequestedChangesState
import software.medusa.codefarm.backend.domain_logic.SubmitHumanReviewOutcome
import software.medusa.codefarm.backend.domain_logic.TaskAttemptFinishedState
import software.medusa.codefarm.backend.domain_logic.TaskForm
import software.medusa.codefarm.backend.domain_logic.TaskStage
import software.medusa.codefarm.backend.domain_logic.createServices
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
import software.medusa.codefarm.backend.worker.publisher.PublishJobHandler
import software.medusa.codefarm.backend.worker.reviewer.AiReviewJobHandler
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
        val published = mutableListOf<Int>()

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

        override fun markReadyForReview(repository: RepositoryName, number: Int) {
          published += number
        }

        override fun ciState(repository: RepositoryName, commit: CommitHash) =
            reportOf(listOf(Check("build", CiState.Success, null)))

        override fun snapshot(repository: RepositoryName, branch: String, commit: CommitHash) =
            git.snapshot(repository, branch, commit)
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
    // The attempt's job finished, and the AI's review is next
    assertIs<WorkJob.AiReviewJob>(claim().job)

    // The early submit was refused, as an ordinary output the model saw
    val outputs =
        services.runs
            .listItems(attempt.runId)
            .map { it.item }
            .filterIsInstance<RunItem.ToolOutput>()
    assertTrue((outputs[1].output as JsonPrimitive).content.startsWith("Error: nothing was pushed"))
    assertEquals("system", model.seen.first().first().role)
  }

  private fun attemptHandler(model: Model) =
      AttemptJobHandler(
          services.work,
          services.runs,
          services.ci,
          AgentLoop(model, services.runs),
          workspaces,
          codeHost,
      )

  private fun claim() = assertNotNull(services.work.claimJob(Duration.ofMinutes(2)))

  private fun commitAndPush(file: String, first: Boolean) =
      listOf(
          ModelToolCall(
              "run",
              """{"command": "echo hi > $file && git add . && git commit -qm $file", """ +
                  """"directory": "medusa-software-hq/codefarm"}""",
          ),
          if (first) {
            ModelToolCall(
                "createPullRequest",
                """{"repository": "medusa-software-hq/codefarm", "title": "Greet", """ +
                    """"description": "Adds a greeting"}""",
            )
          } else {
            ModelToolCall("push", """{"repository": "medusa-software-hq/codefarm"}""")
          },
          ModelToolCall("waitForCi", "{}"),
          ModelToolCall("submit", """{"summary": "Added $file"}"""),
      )

  @Test
  fun `the AI requests changes, which start another attempt, and approves the rework`() =
      runBlocking {
        val cycle = services.cycles.summarizeCycles(person).single { it.state.isCurrent }.id
        assertIs<CreateTaskOutcome.Created>(
            services.tasks.createTask(person, cycle, TaskForm("Greet", "Greet", listOf(repository)))
        )
        services.cycles.runCycle(person, cycle)
        attemptHandler(ScriptedModel(commitAndPush("hello.txt", first = true))).let {
          val claim = claim()
          it.handle(claim, assertIs<WorkJob.AttemptJob>(claim.job))
        }

        val reviewer =
            ScriptedModel(
                listOf(
                    ModelToolCall("readDiff", """{"repository": "medusa-software-hq/codefarm"}"""),
                    ModelToolCall("verdict", """{"approved": false, "feedback": "Add a test"}"""),
                )
            )
        val reviews =
            AiReviewJobHandler(services.work, AgentLoop(reviewer, services.runs), codeHost)
        claim().let { reviews.handle(it, assertIs<WorkJob.AiReviewJob>(it.job)) }

        var dump = assertIs<DumpCycleOutcome.Dumped>(services.cycles.dumpCycle(person, cycle)).dump
        var task = dump.taskDumpById.values.single()
        assertEquals(TaskStage.Work, task.stage)
        val round = assertNotNull(task.executionDump?.aiReviewDump).roundDumps.single()
        val diff =
            services.runs
                .listItems(round.runId)
                .map { it.item }
                .filterIsInstance<RunItem.ToolOutput>()
                .first()
        assertTrue((diff.output as JsonPrimitive).content.contains("+++ b/hello.txt"))

        // The rework sees the feedback, pushes to the same pull request, and goes to round two
        val rework = ScriptedModel(commitAndPush("test.txt", first = false))
        attemptHandler(rework).let {
          val claim = claim()
          it.handle(claim, assertIs<WorkJob.AttemptJob>(claim.job))
        }
        val approver = ScriptedModel(listOf(ModelToolCall("verdict", """{"approved": true}""")))
        AiReviewJobHandler(services.work, AgentLoop(approver, services.runs), codeHost).let {
          val claim = claim()
          it.handle(claim, assertIs<WorkJob.AiReviewJob>(claim.job))
        }

        dump = assertIs<DumpCycleOutcome.Dumped>(services.cycles.dumpCycle(person, cycle)).dump
        task = dump.taskDumpById.values.single()
        assertEquals(TaskStage.HumanReview, task.stage)
        assertEquals(
            listOf(1, 2),
            task.executionDump?.aiReviewDump?.roundDumps?.map { it.reviewedRevision.number },
        )
        assertTrue(approver.seen.single()[1].content.orEmpty().contains("Add a test"))
        assertNull(services.work.claimJob(Duration.ofMinutes(2)))
      }

  private fun dumpTask(cycle: CycleId) =
      assertIs<DumpCycleOutcome.Dumped>(services.cycles.dumpCycle(person, cycle))
          .dump
          .taskDumpById
          .values
          .single()

  private suspend fun handleNext(handle: suspend (JobClaim) -> Unit) = handle(claim())

  /** A running cycle with one task, whose first attempt the AI approved; answers the attempt. */
  private suspend fun approvedByAi(cycle: CycleId): TaskAttemptId {
    assertIs<CreateTaskOutcome.Created>(
        services.tasks.createTask(person, cycle, TaskForm("Greet", "Greet", listOf(repository)))
    )
    services.cycles.runCycle(person, cycle)
    val implementer = attemptHandler(ScriptedModel(commitAndPush("hello.txt", first = true)))
    handleNext { implementer.handle(it, assertIs<WorkJob.AttemptJob>(it.job)) }
    val approver = ScriptedModel(listOf(ModelToolCall("verdict", """{"approved": true}""")))
    val reviewer = AiReviewJobHandler(services.work, AgentLoop(approver, services.runs), codeHost)
    handleNext { reviewer.handle(it, assertIs<WorkJob.AiReviewJob>(it.job)) }
    return assertNotNull(dumpTask(cycle).executionDump).initialAttemptDump.id
  }

  private suspend fun answerInquiry(model: Model) {
    val handler =
        InquiryJobHandler(
            services.work,
            services.laterWork,
            services.runs,
            services.ci,
            AgentLoop(model, services.runs),
            workspaces,
            codeHost,
        )
    handleNext { handler.handle(it, assertIs<WorkJob.InquiryJob>(it.job)) }
  }

  private fun firstOutput(run: RunId) =
      services.runs
          .listItems(run)
          .map { it.item }
          .filterIsInstance<RunItem.ToolOutput>()
          .first()
          .output
          .toString()

  @Test
  fun `a person's question is answered in answer mode, where pushing is refused`() = runBlocking {
    val cycle = services.cycles.summarizeCycles(person).single { it.state.isCurrent }.id
    val first = approvedByAi(cycle)
    assertIs<AskInquiryOutcome.Asked>(services.reviews.askInquiry(person, first, "Why?"))
    assertEquals(
        SubmitHumanReviewOutcome.InquiryOpen,
        services.reviews.submitHumanReview(person, first, Verdict.Approved),
    )
    val answerer =
        ScriptedModel(
            listOf(
                ModelToolCall("push", """{"repository": "medusa-software-hq/codefarm"}"""),
                ModelToolCall("answer", """{"answer": "Because"}"""),
            )
        )
    answerInquiry(answerer)
    val round = assertNotNull(dumpTask(cycle).executionDump?.humanReviewDump).roundDumps.single()
    val inquiry = round.inquiryDumps.single()
    assertEquals(InquiryAnsweredState("Because"), inquiry.state)
    assertTrue(answerer.seen.first().any { it.content.orEmpty().contains("Why?") })
    assertTrue(firstOutput(inquiry.runId).contains("can't change"))
  }

  @Test
  fun `a person requests changes, and approves the rework, which is published`() = runBlocking {
    val cycle = services.cycles.summarizeCycles(person).single { it.state.isCurrent }.id
    val first = approvedByAi(cycle)
    assertIs<AskInquiryOutcome.Asked>(services.reviews.askInquiry(person, first, "Why?"))
    answerInquiry(ScriptedModel(listOf(ModelToolCall("answer", """{"answer": "Because"}"""))))

    // The changes the person asks for start a rework that skips the AI review
    assertEquals(
        SubmitHumanReviewOutcome.Submitted,
        services.reviews.submitHumanReview(
            person,
            first,
            Verdict.ChangesRequested(Feedback("Say hello louder")),
        ),
    )
    val rework = ScriptedModel(commitAndPush("loud.txt", first = false))
    val implementer = attemptHandler(rework)
    handleNext { implementer.handle(it, assertIs<WorkJob.AttemptJob>(it.job)) }
    val brief = rework.seen.first()[1].content.orEmpty()
    assertTrue(brief.contains("Say hello louder") && brief.contains("Because"), brief)
    val task = dumpTask(cycle)
    assertEquals(TaskStage.HumanReview, task.stage)
    val round = assertNotNull(task.executionDump?.humanReviewDump).roundDumps.first()
    val second = assertIs<ReviewRequestedChangesState>(round.state).followUpAttemptDump.id

    // Approval publishes the pull request, and the cycle's last task makes it done
    assertEquals(
        SubmitHumanReviewOutcome.Submitted,
        services.reviews.submitHumanReview(person, second, Verdict.Approved),
    )
    assertEquals(TaskStage.Publication, dumpTask(cycle).stage)
    val publisher = PublishJobHandler(services.work, services.laterWork, codeHost)
    handleNext { publisher.handle(it, assertIs<WorkJob.PublishJob>(it.job)) }
    assertEquals(TaskStage.Published, dumpTask(cycle).stage)
    assertEquals(listOf(7), codeHost.published)
    assertEquals(
        CycleState.Done,
        services.cycles.summarizeCycles(person).single { it.id == cycle }.state,
    )
    assertNull(services.work.claimJob(Duration.ofMinutes(2)))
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
