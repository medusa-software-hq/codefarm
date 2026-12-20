package software.medusa.codefarm.backend.worker

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import software.medusa.codefarm.backend.channel.InMemoryChannel
import software.medusa.codefarm.backend.channel.InMemoryJobBell
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.domain_logic.CreateTaskOutcome
import software.medusa.codefarm.backend.domain_logic.JobClaim
import software.medusa.codefarm.backend.domain_logic.TaskForm
import software.medusa.codefarm.backend.domain_logic.createServices
import software.medusa.codefarm.backend.storage.TestDatabase

class DispatcherTest {
  private val channel = InMemoryChannel()
  private val bell = InMemoryJobBell()
  private val services = createServices(TestDatabase.create(), channel, channel, bell)
  private val person = services.persons.personOf("someone@example.com")
  private val repository = RepositoryName("medusa-software-hq/codefarm")
  private val cycle = services.cycles.summarizeCycles(person).single { it.state.isCurrent }.id

  init {
    services.repositories.addRepository(repository)
  }

  /** Adds a task and runs the cycle, which makes one job. */
  private fun makeJob() {
    services.cycles.stopCycle(person, cycle)
    assertIs<CreateTaskOutcome.Created>(
        services.tasks.createTask(person, cycle, TaskForm("", "Do it", listOf(repository)))
    )
    services.cycles.runCycle(person, cycle)
  }

  private fun dispatch(handler: JobHandler, test: suspend () -> Unit) = runBlocking {
    val dispatcher = launch(Dispatchers.Default) { Dispatcher(services.work, bell, handler).run() }
    try {
      withTimeout(timeout) { test() }
    } finally {
      dispatcher.cancelAndJoin()
    }
  }

  @Test
  fun `wakes on the bell and hands each job to the handler`() {
    val handled = Channel<JobClaim>(Channel.UNLIMITED)
    dispatch({
      services.work.finishJob(it)
      handled.send(it)
    }) {
      makeJob()
      assertIs<WorkJob.AttemptJob>(handled.receive().job)
      makeJob()
      assertIs<WorkJob.AttemptJob>(handled.receive().job)
    }
    assertNull(services.work.claimJob(lease))
    assertNull(services.work.nextDueAt())
  }

  @Test
  fun `a handler that throws fails the job, to be retried later`() {
    val failed = CompletableDeferred<Instant>()
    dispatch({
      failed.complete(Instant.now())
      error("boom")
    }) {
      makeJob()
      val at = failed.await()
      while (services.work.nextDueAt() == null) Thread.sleep(pollMillis)
      val due = assertNotNull(services.work.nextDueAt())
      assertTrue(due > at.plusSeconds(25), "$due after $at")
    }
  }

  @Test
  fun `stopping gives held jobs back`() {
    val started = CompletableDeferred<Unit>()
    dispatch({
      started.complete(Unit)
      awaitCancellation()
    }) {
      makeJob()
      started.await()
    }
    val claim = assertNotNull(services.work.claimJob(lease), "claimable at once")
    assertEquals(0, claim.tries)
  }

  private companion object {
    val timeout = 20.seconds
    val lease: Duration = Duration.ofMinutes(2)
    const val pollMillis = 50L
  }
}
