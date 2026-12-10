package software.medusa.codefarm.backend.worker

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import software.medusa.codefarm.backend.sandbox.SandboxApi
import software.medusa.codefarm.backend.sandbox.SandboxHandle
import software.medusa.codefarm.backend.sandbox.SandboxStarter
import software.medusa.codefarm.backend.storage.ChatMessage
import software.medusa.codefarm.backend.storage.CycleResult
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.JobProgress
import software.medusa.codefarm.backend.storage.JobStore
import software.medusa.codefarm.backend.storage.RepositoryStore
import software.medusa.codefarm.backend.storage.Reviews
import software.medusa.codefarm.backend.storage.TaskDraft
import software.medusa.codefarm.backend.storage.TaskGraphStore
import software.medusa.codefarm.backend.storage.TaskStore
import software.medusa.codefarm.backend.storage.TestDatabase
import software.medusa.codefarm.backend.storage.ToolCall
import software.medusa.codefarm.backend.storage.ToolCallFunction

private val longLease = Duration.ofMinutes(1)

/** Sandboxes whose daemons run in the test's process, each in a temporary workspace. */
private class InProcessSandboxes(private val workerUrl: URI) : SandboxProvider {
  val running = ConcurrentHashMap<String, Pair<String, SandboxHandle>>()

  var started = 0

  override fun tokenOf(name: String) = running[name]?.first

  override fun start(name: String, token: String) {
    started++
    val workspace = Files.createTempDirectory("codefarm-test-sandbox-")
    running[name] = token to SandboxStarter.start(workerUrl, token, workspace)
  }

  override fun delete(name: String) {
    running.remove(name)?.second?.close()
  }
}

/** Runs the agent by hand, with no worker loop, to stop it halfway. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentTest {
  private val llm = FakeLlm()

  private val codeHost = LocalCodeHost().apply { create("acme/widget", mapOf("README.md" to "Hi")) }

  private val dataSource = Database.connect(TestDatabase.create()).also { Database.migrate(it) }

  private val tasks = TaskStore(dataSource)

  private val cycles = CycleStore(dataSource)

  private val graphs = TaskGraphStore(dataSource)

  init {
    RepositoryStore(dataSource).add("acme/widget")
  }

  private val jobs = JobStore(dataSource)

  private val progress = JobProgress(dataSource)

  private val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)

  private val provider = InProcessSandboxes(URI.create("http://localhost:${server.address.port}"))

  private val sandboxes =
      Sandboxes(provider).also {
        server.createContext(SandboxApi.prefix, SandboxEndpoint(it))
        server.executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()
        server.start()
      }

  private val agent =
      Agent(
          jobs,
          progress,
          LlmClient(LlmSettings(apiKey = { "test-key" }, baseUrl = llm.baseUrl)),
          sandboxes,
          codeHost.codeHost,
          WorkerSettings(),
      )

  @AfterAll
  fun stop() {
    server.stop(0)
    llm.close()
    dataSource.close()
    codeHost.close()
  }

  @AfterTest fun reset() = llm.reset()

  /** Adds a task to a current cycle of its own, and runs it. */
  private fun create(): UUID {
    val owner = "someone"
    cycles.cycles(owner).filter { it.state == "running" }.forEach { cycles.stop(owner, it.id) }
    val cycle = checkNotNull((cycles.next(owner) as CycleResult.Done).id)
    val added =
        graphs.addTask(
            owner,
            cycle,
            TaskDraft(
                "Read",
                "Read the README",
                listOf("acme/widget"),
                Reviews(ai = false, human = false),
            ),
        )
    assertTrue(cycles.run(owner, cycle) is CycleResult.Done)
    return checkNotNull((added as CycleResult.Done).id)
  }

  @Test
  fun `carries on with a job whose worker stopped, from its last saved step, in its sandbox`() {
    val id = create()
    val started = provider.started

    // The first worker saves the model's call of a tool, then stops before running it, leaving
    // the sandbox running
    val first = assertNotNull(jobs.claim(Duration.ofMillis(1)))
    sandboxes.open(first.id, Cancellation()).use { sandbox ->
      Tools(first, progress.task(first), sandbox, codeHost.codeHost, progress).prepare()
      sandbox.writeFile("acme/widget/notes.txt", "Left by the first worker")
    }
    val call =
        ToolCall(
            "call-1",
            ToolCallFunction(
                "run",
                """{"command":"cat README.md notes.txt","directory":"acme/widget"}""",
            ),
        )
    progress.append(first, ChatMessage("assistant", null, listOf(call)), Duration.ofMillis(1))
    Thread.sleep(10)

    // Its lease ran out, so another worker takes the job over
    val second = assertNotNull(jobs.claim(longLease))
    assertEquals(first.id, second.id)
    assertEquals(2, second.attempts)
    assertNull(jobs.claim(longLease))

    llm.answers += textAnswer("Read")
    agent.run(second, Cancellation())

    // The first worker can't write anymore
    assertFalse(progress.append(first, ChatMessage("assistant", "Late"), longLease))

    val task = assertNotNull(tasks.task("someone", id))
    val job = task.jobs.single()
    assertEquals("done", job.state)
    assertEquals(
        listOf(
            "Read the README",
            null,
            "Exit code 0\nHiLeft by the first worker",
            "Read",
        ),
        job.messages.map { it.content },
    )
    // It submitted nothing, so it waits for feedback
    assertEquals("work", task.stage)
    assertEquals(1, llm.requests.size)

    // One sandbox served both workers, and went once the job was over
    assertEquals(started + 1, provider.started)
    assertTrue(provider.running.isEmpty())

    // Nobody else sees it
    assertNull(tasks.task("someone else", id))
  }

  @Test
  fun `shows what it's doing before the agent starts`() {
    val id = create()
    val job = assertNotNull(jobs.claim(longLease))

    assertTrue(progress.setStep(job, "Starting the sandbox", longLease))
    assertEquals("Starting the sandbox", tasks.task("someone", id)?.jobs?.last()?.step)

    val steps = mutableListOf<String>()
    sandboxes.open(job.id, Cancellation()).use { sandbox ->
      Tools(job, progress.task(job), sandbox, codeHost.codeHost, progress, onStep = { steps += it })
          .prepare()
    }
    assertEquals(listOf("Cloning acme/widget"), steps)

    llm.answers += textAnswer("Done")
    agent.run(job, Cancellation())

    // Nothing's left to show once it's over
    val task = assertNotNull(tasks.task("someone", id))
    assertEquals("done", task.jobs.last().state)
    assertNull(task.jobs.last().step)
    assertTrue(provider.running.isEmpty())
  }

  @Test
  fun `gives up on a job started too many times`() {
    val id = create()

    repeat(3) {
      val job = assertNotNull(jobs.claim(longLease))
      jobs.release(job)
    }
    // Released jobs don't count; ones whose workers vanished do
    repeat(3) {
      assertNotNull(jobs.claim(Duration.ofMillis(1)))
      Thread.sleep(10)
    }
    val job = assertNotNull(jobs.claim(longLease))
    assertEquals(4, job.attempts)

    agent.run(job, Cancellation())

    val task = assertNotNull(tasks.task("someone", id))
    assertEquals("failed", task.jobs.last().state)
    assertEquals(0, llm.requests.size)
  }
}
