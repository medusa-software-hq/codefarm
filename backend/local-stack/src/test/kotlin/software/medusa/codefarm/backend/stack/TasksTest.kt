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
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import software.medusa.codefarm.backend.service.Created
import software.medusa.codefarm.backend.storage.CycleSummary
import software.medusa.codefarm.backend.storage.CycleView
import software.medusa.codefarm.backend.storage.Repository
import software.medusa.codefarm.backend.storage.TaskRepository
import software.medusa.codefarm.backend.storage.TaskView
import software.medusa.codefarm.backend.storage.TestDatabase
import software.medusa.codefarm.backend.worker.FakeLlm
import software.medusa.codefarm.backend.worker.LlmSettings
import software.medusa.codefarm.backend.worker.LocalCodeHost
import software.medusa.codefarm.backend.worker.OpenedPullRequest
import software.medusa.codefarm.backend.worker.textAnswer
import software.medusa.codefarm.backend.worker.toolCallAnswer

private const val description = "Greet the world\nThanks"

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

  /** The current cycle, which each test starts afresh. */
  private lateinit var current: UUID

  /** Starts each test on a current cycle of its own, being edited, with no tasks. */
  @BeforeTest
  fun freshCycle() {
    val cycles = cycles()
    val running = cycles.singleOrNull { it.state == "running" }
    if (running != null) post("/impl/api/cycles/${running.id}/stop")
    for (draft in cycles.filter { it.state == "draft" }) {
      blocking.exchange<Any, Any>(HttpRequest.DELETE<Any>("/impl/api/cycles/${draft.id}"))
    }
    current = assertNotNull(next())
  }

  private fun cycles(): List<CycleSummary> =
      blocking.retrieve(
          HttpRequest.GET<Any>("/impl/api/cycles"),
          Argument.listOf(CycleSummary::class.java),
      )

  private fun cycle(id: UUID = current): CycleView =
      blocking.retrieve("/impl/api/cycles/$id", CycleView::class.java)

  /** Starts the next cycle. */
  private fun next(): UUID? =
      blocking.retrieve(HttpRequest.POST("/impl/api/cycles/next", ""), Created::class.java).id

  /**
   * Adds a draft task to the cycle, working on [repository], a fresh `acme/widget` by default,
   * reviewed as [reviews] says, depending on the tasks of [dependsOn], its description starting
   * with [lead] if one is given.
   */
  private fun add(
      vararg reviews: String,
      cycle: UUID = current,
      repository: String = newRepository(),
      dependsOn: List<UUID> = emptyList(),
      lead: String = "",
  ): UUID {
    val id =
        assertNotNull(
            blocking
                .retrieve(
                    HttpRequest.POST(
                        "/impl/api/cycles/$cycle/tasks",
                        mapOf(
                            "description" to lead + description,
                            "repositories" to listOf(repository),
                        ) + reviews.associateWith { true },
                    ),
                    Created::class.java,
                )
                .id
        )
    if (dependsOn.isNotEmpty()) setDependencies(id, dependsOn)
    return id
  }

  private fun setDependencies(id: UUID, dependsOn: List<UUID>) {
    blocking.exchange<Any, Any>(
        HttpRequest.PUT("/impl/api/tasks/$id/dependencies", mapOf("dependsOn" to dependsOn))
    )
  }

  /** Adds a task to the cycle, as [add] does, and runs the cycle. */
  private fun create(vararg reviews: String): UUID {
    val id = add(*reviews)
    post("/impl/api/cycles/$current/run")
    return id
  }

  private fun newRepository(): String {
    val repository = "acme/widget-${UUID.randomUUID().toString().take(8)}"
    codeHost.create(repository, mapOf("README.md" to "Widget\n"))
    post("/impl/api/repositories", mapOf("name" to repository))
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

  /**
   * Has the agent commit a line to the README of [repository], and submit it, answering questions
   * that mention [mention] if one is given.
   */
  private fun queueWork(
      repository: String,
      line: String,
      call: String = "call-$line",
      mention: String? = null,
  ) {
    val answer = { text: String ->
      if (mention == null) llm.answers += text else llm.answerMentioning(mention, text)
    }
    answer(
        toolCallAnswer(
            "$call-run",
            "run",
            """{"command":"echo $line >> README.md && git commit -qam $line && cat README.md",""" +
                """"directory":"$repository"}""",
        )
    )
    answer(
        toolCallAnswer(
            "$call-submit",
            "submit",
            """{"repository":"$repository","title":"Greet","description":"Says $line"}""",
        )
    )
    answer(textAnswer("Submitted"))
  }

  @Test
  fun `runs a task in its sandbox, and publishes the work it submits`() {
    val id = create()
    val repository = get(id).repositories.single().name
    val branch = get(id).branch

    queueWork(repository, "Hello")

    val task = awaitRun(id)

    assertEquals("Greet the world", task.title)
    assertEquals("published", task.stage)
    assertEquals(
        listOf("work" to "done", "publish" to "done"),
        task.jobs.map { it.kind to it.state },
    )
    assertEquals(
        listOf(
            description,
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

    val cycle = cycle()
    assertEquals("done", cycle.state)
    assertTrue(
        cycle.tasks.any {
          it.id == id && it.stage == "published" && it.state == "done" && it.activity == null
        }
    )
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
    assertContains(firstReview.first().content.orEmpty(), description)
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
    val first = add("humanReview")
    val repository = get(first).repositories.single().name
    val second = add(repository = repository, dependsOn = listOf(first))
    assertEquals("draft", get(second).stage)
    assertEquals(listOf(first), cycle().tasks.single { it.id == second }.dependsOn)

    queueWork(repository, "Hello")
    post("/impl/api/cycles/$current/run")
    assertEquals("human_review", awaitRun(first).stage)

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
    assertEquals("done", cycle().state)
  }

  @Test
  fun `has the agent resolve the conflicts of merging the work it builds on`() {
    val repository = newRepository()
    val first = add(repository = repository, lead = "alpha ")
    val second = add(repository = repository, lead = "beta ")
    val third = add(repository = repository, dependsOn = listOf(first, second), lead = "gamma ")

    // The first two run at once, each adding its own line where the other adds its own
    queueWork(repository, "Hello", mention = "alpha ")
    queueWork(repository, "Bye", mention = "beta ")
    llm.answerMentioning(
        "gamma ",
        toolCallAnswer(
            "resolve",
            "run",
            """{"command":"git status --short","directory":"$repository"}""",
        ),
    )
    llm.answerMentioning("gamma ", textAnswer("Can't resolve it"))
    post("/impl/api/cycles/$current/run")
    awaitRun(first)
    awaitRun(second)

    val task = awaitRun(third)
    assertEquals("work", task.stage)
    assertEquals("UU README.md", task.jobs.single().messages[2].content?.lines()?.get(1))
    assertTrue(llm.requests.any { "gamma " in it && "conflicted: resolve the conflicts" in it })
  }

  @Test
  fun `freezes the graph while the cycle runs, until it's stopped`() {
    llm.gate = CountDownLatch(1)
    val repository = newRepository()
    val id = add(repository = repository)
    post("/impl/api/cycles/$current/run")
    val form = mapOf("description" to "Again", "repositories" to listOf(repository))

    val frozen =
        assertFailsWith<HttpClientResponseException> {
          blocking.exchange<Any, Any>(HttpRequest.PUT("/impl/api/tasks/$id", form))
        }
    assertEquals(HttpStatus.CONFLICT, frozen.status)
    val adding =
        assertFailsWith<HttpClientResponseException> {
          post("/impl/api/cycles/$current/tasks", form)
        }
    assertEquals(HttpStatus.CONFLICT, adding.status)

    post("/impl/api/cycles/$current/stop")
    llm.gate.countDown()
    assertEquals("cancelled", awaitRun(id).jobs.single().state)
    assertEquals("editing", cycle().state)
    assertEquals("draft", get(id).stage)

    blocking.exchange<Any, Any>(HttpRequest.PUT("/impl/api/tasks/$id", form))
    assertEquals("Again", get(id).description)
    assertEquals(listOf(repository), get(id).repositories.map { it.name })

    // Run again: it carries on its log, told of the change, rather than starting it over
    llm.answerMentioning("The task changed", textAnswer("Done"))
    post("/impl/api/cycles/$current/run")
    val task = awaitRun(id)
    assertEquals(2, task.jobs.size)
    assertEquals(
        listOf(
            "The task changed, it now reads:\n\nAgain",
            "Done",
        ),
        task.jobs.last().messages.map { it.content },
    )
  }

  @Test
  fun `refuses dependencies that would loop, or aren't in the cycle`() {
    val first = add()
    val second = add(dependsOn = listOf(first))

    for (dependsOn in listOf(listOf(second), listOf(first), listOf(UUID.randomUUID()))) {
      val exception =
          assertFailsWith<HttpClientResponseException> { setDependencies(first, dependsOn) }
      assertEquals(HttpStatus.BAD_REQUEST, exception.status)
    }
    assertTrue(cycle().tasks.single { it.id == first }.dependsOn.isEmpty())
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
  fun `deletes a task while the cycle is edited`() {
    val id = add()

    blocking.exchange<Any, Any>(HttpRequest.DELETE<Any>("/impl/api/tasks/$id"))

    val exception = assertFailsWith<HttpClientResponseException> { get(id) }
    assertEquals(HttpStatus.NOT_FOUND, exception.status)
    assertTrue(cycle().tasks.isEmpty())
  }

  @Test
  fun `keeps a sequence of cycles, of which only the current one runs`() {
    val drafted =
        assertNotNull(
            blocking.retrieve(HttpRequest.POST("/impl/api/cycles", ""), Created::class.java).id
        )
    val planned = add(cycle = drafted)
    val dropped =
        assertNotNull(
            blocking.retrieve(HttpRequest.POST("/impl/api/cycles", ""), Created::class.java).id
        )

    // A draft cycle doesn't run; the current one can't be left while it runs
    val notCurrent =
        assertFailsWith<HttpClientResponseException> { post("/impl/api/cycles/$drafted/run") }
    assertEquals(HttpStatus.CONFLICT, notCurrent.status)
    llm.gate = CountDownLatch(1)
    val unfinished = create()
    val running = assertFailsWith<HttpClientResponseException> { next() }
    assertEquals(HttpStatus.CONFLICT, running.status)

    // Once it's stopped, the next draft becomes current, with the tasks planned in it
    post("/impl/api/cycles/$current/stop")
    llm.gate.countDown()
    val past = current
    assertEquals(drafted, next())
    current = drafted
    assertEquals(listOf("past", "editing", "draft"), cycles().takeLast(3).map { it.state })
    assertEquals((1..cycles().size).toList(), cycles().map { it.number })
    assertEquals(listOf(planned), cycle().tasks.map { it.id })

    // The past cycle keeps its unfinished task, and can't change
    assertEquals("draft", cycle(past).tasks.single { it.id == unfinished }.stage)
    val adding =
        assertFailsWith<HttpClientResponseException> {
          post(
              "/impl/api/cycles/$past/tasks",
              mapOf("description" to description, "repositories" to listOf(newRepository())),
          )
        }
    assertEquals(HttpStatus.CONFLICT, adding.status)
    val deletingPast =
        assertFailsWith<HttpClientResponseException> {
          blocking.exchange<Any, Any>(HttpRequest.DELETE<Any>("/impl/api/cycles/$past"))
        }
    assertEquals(HttpStatus.CONFLICT, deletingPast.status)

    // A draft cycle can be deleted
    blocking.exchange<Any, Any>(HttpRequest.DELETE<Any>("/impl/api/cycles/$dropped"))
    assertTrue(cycles().none { it.id == dropped })
  }

  @Test
  fun `refuses a task that picks no repository, or one that isn't listed`() {
    for (repositories in listOf(emptyList(), listOf("acme/unlisted"))) {
      val exception =
          assertFailsWith<HttpClientResponseException> {
            post(
                "/impl/api/cycles/$current/tasks",
                mapOf("description" to "Fix the bug", "repositories" to repositories),
            )
          }

      assertEquals(HttpStatus.BAD_REQUEST, exception.status)
      assertNotNull(exception.response)
    }
    assertTrue(cycle().tasks.isEmpty())
  }

  @Test
  fun `lists repositories, once each, and takes off those no unpublished task works on`() {
    val repository = newRepository()
    val listed = repositories()
    assertTrue(repository in listed)
    assertEquals(listed.sortedBy { it.lowercase() }, listed)

    val again =
        assertFailsWith<HttpClientResponseException> {
          post("/impl/api/repositories", mapOf("name" to repository.uppercase()))
        }
    assertEquals(HttpStatus.CONFLICT, again.status)
    val unnamed =
        assertFailsWith<HttpClientResponseException> {
          post("/impl/api/repositories", mapOf("name" to "https://github.com/$repository"))
        }
    assertEquals(HttpStatus.BAD_REQUEST, unnamed.status)

    // A task picks it as it's written in any case, and works on it as it's listed
    val id =
        assertNotNull(
            blocking
                .retrieve(
                    HttpRequest.POST(
                        "/impl/api/cycles/$current/tasks",
                        mapOf(
                            "description" to "Greet",
                            "repositories" to listOf(repository.uppercase()),
                        ),
                    ),
                    Created::class.java,
                )
                .id
        )
    assertEquals(listOf(repository), get(id).repositories.map { it.name })
    assertEquals(listOf(repository), cycle().tasks.single { it.id == id }.repositories)
    assertTrue(listed().single { it.name == repository }.inUse)

    val used = assertFailsWith<HttpClientResponseException> { removeRepository(repository) }
    assertEquals(HttpStatus.CONFLICT, used.status)
    assertTrue(repository in repositories())

    blocking.exchange<Any, Any>(HttpRequest.DELETE<Any>("/impl/api/tasks/$id"))
    assertFalse(listed().single { it.name == repository }.inUse)
    removeRepository(repository)
    assertTrue(repository !in repositories())
    val gone = assertFailsWith<HttpClientResponseException> { removeRepository(repository) }
    assertEquals(HttpStatus.NOT_FOUND, gone.status)
  }

  private fun repositories(): List<String> = listed().map { it.name }

  private fun listed(): List<Repository> =
      blocking.retrieve(
          HttpRequest.GET<Any>("/impl/api/repositories"),
          Argument.listOf(Repository::class.java),
      )

  private fun removeRepository(name: String) {
    blocking.exchange<Any, Any>(HttpRequest.DELETE<Any>("/impl/api/repositories/$name"))
  }
}
