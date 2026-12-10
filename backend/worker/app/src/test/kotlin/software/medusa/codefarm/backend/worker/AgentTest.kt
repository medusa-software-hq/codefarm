package software.medusa.codefarm.backend.worker

import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import software.medusa.codefarm.backend.storage.ChatMessage
import software.medusa.codefarm.backend.storage.ConversationStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.FileStore
import software.medusa.codefarm.backend.storage.JobStore
import software.medusa.codefarm.backend.storage.TestDatabase
import software.medusa.codefarm.backend.storage.ToolCall
import software.medusa.codefarm.backend.storage.ToolCallFunction

private val longLease = Duration.ofMinutes(1)

/** Runs the agent by hand, with no worker loop, to stop it halfway. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentTest {
  private val llm = FakeLlm()

  private val dataSource = Database.connect(TestDatabase.create()).also { Database.migrate(it) }

  private val conversations = ConversationStore(dataSource)

  private val jobs = JobStore(dataSource)

  private val agent =
      Agent(
          jobs,
          LlmClient(LlmSettings(apiKey = { "test-key" }, baseUrl = llm.baseUrl)),
          Tools(FileStore(dataSource)),
          WorkerSettings(),
      )

  @AfterAll
  fun stop() {
    llm.close()
    dataSource.close()
  }

  @AfterTest fun reset() = llm.reset()

  @Test
  fun `carries on with a job whose worker stopped, from its last saved step`() {
    val id = conversations.start("someone", "Sum", "What's 1 + 2?")

    // The first worker saves the model's call of a tool, then stops before running it
    val first = assertNotNull(jobs.claim(Duration.ofMillis(1)))
    val call = ToolCall("call-1", ToolCallFunction("calculate", """{"expression":"1 + 2"}"""))
    jobs.append(first, ChatMessage("assistant", null, listOf(call)), Duration.ofMillis(1))
    Thread.sleep(10)

    // Its lease ran out, so another worker takes the job over
    val second = assertNotNull(jobs.claim(longLease))
    assertEquals(first.id, second.id)
    assertEquals(2, second.attempts)
    assertNull(jobs.claim(longLease))

    llm.answers += textAnswer("Three")
    agent.run(second, Cancellation())

    // The first worker can't write anymore
    assertFalse(jobs.append(first, ChatMessage("assistant", "Late"), longLease))

    val conversation = assertNotNull(conversations.conversation("someone", id))
    assertEquals("done", conversation.job?.state)
    assertEquals(
        listOf("What's 1 + 2?", null, "3", "Three"),
        conversation.messages.map { it.content },
    )
    assertEquals(1, llm.requests.size)

    // Nobody else sees it
    assertNull(conversations.conversation("someone else", id))
  }

  @Test
  fun `gives up on a job started too many times`() {
    val id = conversations.start("someone", "Sum", "What's 1 + 2?")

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

    val conversation = assertNotNull(conversations.conversation("someone", id))
    assertEquals("failed", conversation.job?.state)
    assertEquals(0, llm.requests.size)
  }
}
