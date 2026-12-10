package software.medusa.codefarm.backend.stack

import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import java.net.URI
import java.util.UUID
import java.util.concurrent.CountDownLatch
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import software.medusa.codefarm.backend.service.Created
import software.medusa.codefarm.backend.storage.TaskRepository
import software.medusa.codefarm.backend.storage.TaskSummary
import software.medusa.codefarm.backend.storage.TaskView
import software.medusa.codefarm.backend.storage.TestDatabase
import software.medusa.codefarm.backend.worker.FakeLlm
import software.medusa.codefarm.backend.worker.LlmSettings
import software.medusa.codefarm.backend.worker.LocalCodeHost
import software.medusa.codefarm.backend.worker.OpenedPullRequest
import software.medusa.codefarm.backend.worker.textAnswer
import software.medusa.codefarm.backend.worker.toolCallAnswer

private const val description = "Greet in https://github.com/acme/widget\nThanks"

/**
 * The service and the worker, as the cluster runs them, on a database of their own, with tasks'
 * sandboxes in the test's process and repositories in a code host of the test's own.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TasksTest {
  private val llm = FakeLlm()

  private val codeHost = LocalCodeHost()

  private val stack =
      StackStarter.start(
          databaseUrl = TestDatabase.create(),
          llm =
              LlmSettings(
                  apiKey = { "test-key" },
                  baseUrl = llm.baseUrl,
                  model = "test/model",
                  systemPrompt = "Be brief.",
              ),
          codeHost = codeHost.codeHost,
      )

  private val client =
      HttpClient.create(URI.create("http://localhost:${stack.service.port}").toURL())

  @AfterAll
  fun stop() {
    client.close()
    stack.close()
    llm.close()
    codeHost.close()
  }

  @AfterTest fun reset() = llm.reset()

  private val blocking
    get() = client.toBlocking()

  /** Creates a task working on a fresh `acme/widget`. */
  private fun create(): UUID {
    val repository = "acme/widget-${UUID.randomUUID().toString().take(8)}"
    codeHost.create(repository, mapOf("README.md" to "Widget\n"))
    return blocking
        .retrieve(
            HttpRequest.POST(
                "/impl/api/tasks",
                mapOf("description" to description.replace("acme/widget", repository)),
            ),
            Created::class.java,
        )
        .id
  }

  private fun get(id: UUID): TaskView =
      blocking.retrieve("/impl/api/tasks/$id", TaskView::class.java)

  private fun post(path: String, body: Any = "") {
    blocking.exchange<Any, Any>(HttpRequest.POST(path, body))
  }

  /** Reads the task until its run is over. */
  private fun awaitRun(id: UUID): TaskView {
    repeat(400) {
      val task = get(id)
      if (task.job?.state !in setOf("queued", "running")) return task
      Thread.sleep(50)
    }
    fail("The run took too long")
  }

  @Test
  fun `runs a task in its sandbox, and publishes its work`() {
    val id = create()
    val repository = get(id).repositories.single().name
    val branch = get(id).branch

    llm.answers +=
        toolCallAnswer(
            "call-1",
            "run",
            """{"command":"echo Hello >> README.md && git commit -qam Greet && cat README.md",""" +
                """"directory":"$repository"}""",
        )
    llm.answers +=
        toolCallAnswer(
            "call-2",
            "publish",
            """{"repository":"$repository","title":"Greet","description":"Says hello"}""",
        )
    llm.answers += textAnswer("Publ", "ished")

    val task = awaitRun(id)

    assertEquals("Greet in https://github.com/$repository", task.title)
    assertEquals("done", task.job?.state)
    assertEquals(
        listOf(
            description.replace("acme/widget", repository),
            null,
            "Exit code 0\nWidget\nHello\n",
            null,
            "Published to `$branch`: https://example.com/$repository/pull/1",
            "Published",
        ),
        task.messages.map { it.content },
    )
    assertEquals(
        listOf(TaskRepository(repository, "https://example.com/$repository/pull/1")),
        task.repositories,
    )

    // Published as the task's branch, from which a pull request was opened to the default one
    assertEquals("Widget\nHello\n", codeHost.fileOf(repository, branch, "README.md"))
    assertEquals("Widget\n", codeHost.fileOf(repository, "main", "README.md"))
    assertEquals(
        OpenedPullRequest(repository, branch, "main", "Greet", "Says hello"),
        codeHost.pullRequests.last(),
    )

    val request = llm.requests.first()
    assertContains(request, "\"model\":\"test/model\"")
    assertContains(request, """"name":"publish"""")
    assertContains(request, """{"role":"system","content":"Be brief."}""")
    assertContains(request, "on the branch `$branch`")

    val summaries =
        blocking.retrieve(
            HttpRequest.GET<Any>("/impl/api/tasks"),
            Argument.listOf(TaskSummary::class.java),
        )
    assertTrue(summaries.any { it.id == id && it.state == "done" })
  }

  @Test
  fun `runs a task again with feedback, from its published branch`() {
    val id = create()
    val repository = get(id).repositories.single().name

    llm.answers +=
        toolCallAnswer(
            "call-1",
            "run",
            """{"command":"echo Hello >> README.md && git commit -qam Greet","directory":"$repository"}""",
        )
    llm.answers +=
        toolCallAnswer(
            "call-2",
            "publish",
            """{"repository":"$repository","title":"Greet","description":"Says hello"}""",
        )
    llm.answers += textAnswer("Published")
    awaitRun(id)

    // A new sandbox, which brings in what was published
    llm.answers += toolCallAnswer("call-3", "read_file", """{"path":"$repository/README.md"}""")
    llm.answers += textAnswer("Read")
    post("/impl/api/tasks/$id/feedback", mapOf("content" to "Read it back"))

    val task = awaitRun(id)
    assertEquals("done", task.job?.state)
    assertEquals(
        listOf("Read it back", null, "Widget\nHello\n", "Read"),
        task.messages.drop(6).map { it.content },
    )
  }

  @Test
  fun `tells the agent what it can't publish`() {
    val id = create()
    val repository = get(id).repositories.single().name

    llm.answers +=
        toolCallAnswer(
            "call-1",
            "run",
            """{"command":"echo Hello >> README.md","directory":"$repository"}""",
        )
    llm.answers +=
        toolCallAnswer(
            "call-2",
            "publish",
            """{"repository":"$repository","title":"Greet","description":"Says hello"}""",
        )
    llm.answers +=
        toolCallAnswer(
            "call-3",
            "publish",
            """{"repository":"acme/other","title":"Greet","description":"Says hello"}""",
        )
    llm.answers += textAnswer("Gave up")

    val task = awaitRun(id)
    assertEquals(
        listOf(
            "Error: Commit or discard these changes first:\n M README.md\n",
            "Error: The task works on `$repository`, not `acme/other`",
        ),
        task.messages.filter { it.role == "tool" }.drop(1).map { it.content },
    )
    assertNull(task.repositories.single().pullRequestUrl)
  }

  @Test
  fun `refuses feedback while the task runs, and stops it`() {
    llm.gate = CountDownLatch(1)
    val id = create()

    val exception =
        assertFailsWith<HttpClientResponseException> {
          post("/impl/api/tasks/$id/feedback", mapOf("content" to "Hi"))
        }
    assertEquals(HttpStatus.CONFLICT, exception.status)

    post("/impl/api/tasks/$id/cancel")
    llm.gate.countDown()

    val task = awaitRun(id)
    assertEquals("cancelled", task.job?.state)
    assertEquals(1, task.messages.size)
  }

  @Test
  fun `tells when the model fails, and tries again`() {
    llm.status = 500
    val id = create()

    val failed = awaitRun(id)
    assertEquals("failed", failed.job?.state)
    assertEquals("Asking the model failed", failed.job?.error)

    llm.status = 200
    llm.answers += textAnswer("Done")
    post("/impl/api/tasks/$id/retry")

    assertEquals("Done", awaitRun(id).messages.last().content)
  }

  @Test
  fun `deletes a task`() {
    llm.answers += textAnswer("Done")
    val id = create()
    awaitRun(id)

    blocking.exchange<Any, Any>(HttpRequest.DELETE<Any>("/impl/api/tasks/$id"))

    val exception = assertFailsWith<HttpClientResponseException> { get(id) }
    assertEquals(HttpStatus.NOT_FOUND, exception.status)
  }

  @Test
  fun `refuses a task that names no repository`() {
    val exception =
        assertFailsWith<HttpClientResponseException> {
          post("/impl/api/tasks", mapOf("description" to "Fix the bug"))
        }

    assertEquals(HttpStatus.BAD_REQUEST, exception.status)
    assertNotNull(exception.response)
  }
}
