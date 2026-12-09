package software.medusa.codefarm.origin.service

import io.micronaut.context.annotation.Property
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import io.micronaut.test.support.TestPropertyProvider
import jakarta.inject.Inject
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

private val longLease = Duration.ofMinutes(1)

/** Runs the agent by hand, as no worker runs in this process, to stop it halfway. */
@MicronautTest
@Property(name = roleProperty, value = serviceRole)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentTest : TestPropertyProvider {
  private val llm = FakeLlm()

  @Inject lateinit var conversations: ConversationStore

  @Inject lateinit var jobs: JobStore

  @Inject lateinit var agent: Agent

  override fun getProperties() =
      mapOf(
          "codefarm.database.url" to TestDatabase.create(),
          "codefarm.llm.base-url" to llm.baseUrl,
          "codefarm.llm.api-key" to "test-key",
      )

  @AfterTest fun reset() = llm.reset()

  @AfterAll fun stopLlm() = llm.close()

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
