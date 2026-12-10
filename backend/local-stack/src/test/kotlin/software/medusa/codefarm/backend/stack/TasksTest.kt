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

  /**
   * Creates a task working on [repository], a fresh `acme/widget` by default, reviewed as [reviews]
   * says, depending on the tasks of [dependsOn].
   */
  private fun create(
      vararg reviews: String,
      repository: String = newRepository(),
      dependsOn: List<UUID> = emptyList(),
  ): UUID =
      blocking
          .retrieve(
              HttpRequest.POST(
                  "/impl/api/tasks",
                  mapOf(
                      "description" to description.replace("acme/widget", repository),
                      "dependsOn" to dependsOn,
                  ) + reviews.associateWith { true },
              ),
              Created::class.java,
          )
          .id

  private fun newRepository(): String {
    val repository = "acme/widget-${UUID.randomUUID().toString().take(8)}"
    codeHost.create(repository, mapOf("README.md" to "Widget\n"))
    return repository
  }

  private fun get(id: UUID): TaskView =
      blocking.retrieve("/impl/api/tasks/$id", TaskView::class.java)

  private fun post(path: String, body: Any = "") {
    blocking.exchange<Any, Any>(HttpRequest.POST(path, body))
  }

  /** Reads the task until none of its jobs runs. */
  private fun awaitRun(id: UUID): TaskView {
    repeat(400) {
      val task = get(id)
      if (task.jobs.none { it.state in setOf("queued", "running") }) return task
      Thread.sleep(50)
    }
    fail("The run took too long")
  }

  /** Has the agent commit a line to the README of [repository], and submit it. */
  private fun queueWork(repository: String, line: String, call: String = "call-$line") {
    llm.answers +=
        toolCallAnswer(
            "$call-run",
            "run",
            """{"command":"echo $line >> README.md && git commit -qam $line && cat README.md",""" +
                """"directory":"$repository"}""",
        )
    llm.answers +=
        toolCallAnswer(
            "$call-submit",
            "submit",
            """{"repository":"$repository","title":"Greet","description":"Says $line"}""",
        )
    llm.answers += textAnswer("Submitted")
  }

  @Test
  fun `runs a task in its sandbox, and publishes the work it submits`() {
    val id = create()
    val repository = get(id).repositories.single().name
    val branch = get(id).branch

    queueWork(repository, "Hello")

    val task = awaitRun(id)

    assertEquals("Greet in https://github.com/$repository", task.title)
    assertEquals("published", task.stage)
    assertEquals(
        listOf("work" to "done", "publish" to "done"),
        task.jobs.map { it.kind to it.state },
    )
    assertEquals(
        listOf(
            description.replace("acme/widget", repository),
            null,
            "Exit code 0\nWidget\nHello\n",
            null,
            "Submitted to `$branch`.",
            "Submitted",
        ),
        task.jobs.first().messages.map { it.content },
    )
    assertEquals(
        listOf(
            TaskRepository(
                repository,
                "Greet",
                "Says Hello",
                "https://example.com/$repository/pull/1",
            )
        ),
        task.repositories,
    )

    // Pushed to the task's branch, from which a pull request was opened to the default one
    assertEquals("Widget\nHello\n", codeHost.fileOf(repository, branch, "README.md"))
    assertEquals("Widget\n", codeHost.fileOf(repository, "main", "README.md"))
    assertEquals(
        OpenedPullRequest(repository, branch, "main", "Greet", "Says Hello"),
        codeHost.pullRequests.last(),
    )

    val request = llm.requests.first()
    assertContains(request, "\"model\":\"test/model\"")
    assertContains(request, """"name":"submit"""")
    assertContains(request, """{"role":"system","content":"You are Codefarm,""")
    assertContains(request, "on the branch `$branch`")

    val summaries =
        blocking.retrieve(
            HttpRequest.GET<Any>("/impl/api/tasks"),
            Argument.listOf(TaskSummary::class.java),
        )
    assertTrue(summaries.any { it.id == id && it.stage == "published" && it.state == "done" })
  }

  @Test
  fun `runs a task again with feedback, from its submitted branch`() {
    val id = create()
    val repository = get(id).repositories.single().name
    queueWork(repository, "Hello")
    awaitRun(id)

    // A new sandbox, which brings in what was submitted, and updates the pull request
    queueWork(repository, "Again")
    post("/impl/api/tasks/$id/feedback", mapOf("content" to "Greet again"))

    val task = awaitRun(id)
    assertEquals("published", task.stage)
    assertEquals(
        listOf("Greet again", null, "Exit code 0\nWidget\nHello\nAgain\n"),
        task.jobs[2].messages.take(3).map { it.content },
    )
    assertEquals(
        "https://example.com/$repository/pull/1",
        task.repositories.single().pullRequestUrl,
    )
    assertEquals("Says Again", codeHost.pullRequests.last().body)
  }

  @Test
  fun `has an AI review the work, sending it back until it approves`() {
    val id = create("aiReview")
    val repository = get(id).repositories.single().name

    queueWork(repository, "Hello")
    llm.answers +=
        toolCallAnswer(
            "review-1-diff",
            "run",
            """{"command":"git diff --stat origin/HEAD...HEAD","directory":"$repository"}""",
        )
    llm.answers +=
        toolCallAnswer("review-1-verdict", "request_changes", """{"feedback":"Say bye too"}""")
    queueWork(repository, "Bye")
    llm.answers += toolCallAnswer("review-2-verdict", "approve", """{"summary":"Fine"}""")

    val task = awaitRun(id)
    assertEquals("published", task.stage)
    assertEquals(
        listOf("work", "review", "work", "review", "publish"),
        task.jobs.map { it.kind },
    )
    assertTrue(task.jobs.all { it.state == "done" })
    assertEquals(listOf(null, false, null, true, null), task.jobs.map { it.approved })

    // The reviewer was told the task and the work, and saw it against the default branch
    val firstReview = task.jobs[1].messages
    assertContains(firstReview.first().content.orEmpty(), "Greet in https://github.com/$repository")
    assertContains(firstReview.first().content.orEmpty(), "Says Hello")
    assertContains(firstReview[2].content.orEmpty(), "README.md | 1 +")
    assertEquals(
        "The AI review asked for changes:\n\nSay bye too",
        task.jobs[2].messages.first().content,
    )
    // The second review is told the feedback, and the agent's next run carries on its own log
    assertContains(task.jobs[3].messages.first().content.orEmpty(), "Say bye too")
    assertTrue(llm.requests.toList()[4].contains("Says Hello"))
    assertEquals("Says Bye", codeHost.pullRequests.last().body)
  }

  @Test
  fun `waits for the person's review, then publishes`() {
    val id = create("humanReview")
    val repository = get(id).repositories.single().name

    queueWork(repository, "Hello")
    val waiting = awaitRun(id)
    assertEquals("human_review", waiting.stage)
    assertNull(waiting.repositories.single().pullRequestUrl)
    assertTrue(codeHost.pullRequests.none { it.repository == repository })

    // Feedback sends it back to the agent, and it waits again
    queueWork(repository, "Bye")
    post("/impl/api/tasks/$id/feedback", mapOf("content" to "Say bye too"))
    assertEquals("human_review", awaitRun(id).stage)

    post("/impl/api/tasks/$id/approve")
    val task = awaitRun(id)
    assertEquals("published", task.stage)
    assertEquals(listOf("work", "work", "publish"), task.jobs.map { it.kind })
    assertEquals(
        "https://example.com/$repository/pull/1",
        task.repositories.single().pullRequestUrl,
    )

    // There's nothing to approve once it's published
    val exception =
        assertFailsWith<HttpClientResponseException> { post("/impl/api/tasks/$id/approve") }
    assertEquals(HttpStatus.CONFLICT, exception.status)
  }

  @Test
  fun `waits for feedback when the agent submits nothing`() {
    val id = create()
    llm.answers += textAnswer("Which greeting?")

    val task = awaitRun(id)
    assertEquals("work", task.stage)
    assertEquals(listOf("work" to "done"), task.jobs.map { it.kind to it.state })
  }

  @Test
  fun `waits for the tasks it depends on, then builds on their work`() {
    val first = create("humanReview")
    val repository = get(first).repositories.single().name
    queueWork(repository, "Hello")
    assertEquals("human_review", awaitRun(first).stage)

    val second = create(repository = repository, dependsOn = listOf(first))
    val waiting = get(second)
    assertEquals("waiting", waiting.stage)
    assertTrue(waiting.jobs.isEmpty())
    assertEquals(listOf(first), waiting.dependsOn.map { it.id })
    assertEquals(listOf(second), get(first).dependents.map { it.id })
    val exception =
        assertFailsWith<HttpClientResponseException> {
          post("/impl/api/tasks/$second/feedback", mapOf("content" to "Start"))
        }
    assertEquals(HttpStatus.CONFLICT, exception.status)

    // Publishing the first starts the second, on its own branch, from the first's work
    queueWork(repository, "Bye", call = "second")
    post("/impl/api/tasks/$first/approve")
    awaitRun(first)
    val task = awaitRun(second)
    assertEquals("published", task.stage)
    assertEquals("Exit code 0\nWidget\nHello\nBye\n", task.jobs.first().messages[2].content)
    assertEquals("Widget\nHello\nBye\n", codeHost.fileOf(repository, task.branch, "README.md"))
    assertContains(llm.requests.last(), "It builds on the published work")
    assertContains(llm.requests.last(), get(first).branch)
  }

  @Test
  fun `starts a task once the task it waited for is deleted`() {
    val first = create("humanReview")
    queueWork(get(first).repositories.single().name, "Hello")
    awaitRun(first)
    val second = create(dependsOn = listOf(first))
    assertEquals("waiting", get(second).stage)

    llm.answers += textAnswer("Which greeting?")
    blocking.exchange<Any, Any>(HttpRequest.DELETE<Any>("/impl/api/tasks/$first"))

    val task = awaitRun(second)
    assertEquals("work", task.stage)
    assertEquals(listOf("work" to "done"), task.jobs.map { it.kind to it.state })
    assertTrue(task.dependsOn.isEmpty())
  }

  @Test
  fun `refuses to depend on a task that isn't there`() {
    val exception =
        assertFailsWith<HttpClientResponseException> {
          create(dependsOn = listOf(UUID.randomUUID()))
        }
    assertEquals(HttpStatus.BAD_REQUEST, exception.status)
  }

  @Test
  fun `tells the agent what it can't submit`() {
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
            "submit",
            """{"repository":"$repository","title":"Greet","description":"Says hello"}""",
        )
    llm.answers +=
        toolCallAnswer(
            "call-3",
            "submit",
            """{"repository":"acme/other","title":"Greet","description":"Says hello"}""",
        )
    llm.answers += toolCallAnswer("call-4", "approve", """{"summary":"Fine"}""")
    llm.answers += textAnswer("Gave up")

    val task = awaitRun(id)
    assertEquals(
        listOf(
            "Error: Commit or discard these changes first:\n M README.md\n",
            "Error: The task works on `$repository`, not `acme/other`",
            "Error: There's no tool named `approve`",
        ),
        task.jobs.single().messages.filter { it.role == "tool" }.drop(1).map { it.content },
    )
    assertEquals("work", task.stage)
    assertNull(task.repositories.single().title)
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
    assertEquals("cancelled", task.jobs.single().state)
    assertEquals(1, task.jobs.single().messages.size)
  }

  @Test
  fun `tells when the model fails, and tries again`() {
    llm.status = 500
    val id = create()

    val failed = awaitRun(id).jobs.single()
    assertEquals("failed", failed.state)
    assertEquals("Asking the model failed", failed.error)

    llm.status = 200
    llm.answers += textAnswer("Done")
    post("/impl/api/tasks/$id/retry")

    assertEquals("Done", awaitRun(id).jobs.last().messages.last().content)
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
