package software.medusa.codefarm.backend.domain_logic

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import software.medusa.codefarm.backend.channel.InMemoryChannel
import software.medusa.codefarm.backend.channel.InMemoryJobBell
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.storage.TestDatabase

class WorkTest {
  private val channel = InMemoryChannel()
  private val services = createServices(TestDatabase.create(), channel, channel, InMemoryJobBell())
  private val person = services.persons.personOf("someone@example.com")
  private val repository = RepositoryName("medusa-software-hq/codefarm")
  private val lease = Duration.ofMinutes(2)

  init {
    services.repositories.addRepository(repository)
  }

  private val cycle = services.cycles.summarizeCycles(person).single { it.state.isCurrent }.id

  private fun createTask(title: String) =
      assertIs<CreateTaskOutcome.Created>(
              services.tasks.createTask(person, cycle, TaskForm(title, "Do it", listOf(repository)))
          )
          .id

  private fun dump() =
      assertIs<DumpCycleOutcome.Dumped>(services.cycles.dumpCycle(person, cycle)).dump

  @Test
  fun `running a cycle starts the tasks that are ready, and only those`() {
    val first = createTask("First")
    val second = createTask("Second")
    services.tasks.setTaskDependencies(person, second, listOf(first))

    assertEquals(RunCycleOutcome.Started, services.cycles.runCycle(person, cycle))

    val dump = dump()
    assertEquals(CycleState.Running, dump.state)
    val started = dump.taskDumpById.getValue(first)
    assertEquals(TaskStage.Work, started.stage)
    assertEquals(
        TaskAttemptInProgressState(stuck = false),
        assertNotNull(started.executionDump).initialAttemptDump.state,
    )
    assertEquals(TaskStage.Waiting, dump.taskDumpById.getValue(second).stage)

    val claim = assertNotNull(services.work.claimJob(lease))
    assertEquals(WorkJob.AttemptJob(started.executionDump!!.initialAttemptDump.id), claim.job)
    assertNull(services.work.claimJob(lease), "the only job is held")
  }

  @Test
  fun `a running cycle is frozen until it's stopped, and started tasks stay started`() {
    val task = createTask("Task")
    services.cycles.runCycle(person, cycle)
    assertEquals(
        RunCycleOutcome.NotStopped(CycleState.Running),
        services.cycles.runCycle(person, cycle),
    )
    assertIs<UpdateTaskOutcome.CycleNotEditable>(
        services.tasks.updateTask(person, task, TaskForm("Other", "Do it", listOf(repository)))
    )

    assertEquals(StopCycleOutcome.Stopped, services.cycles.stopCycle(person, cycle))
    assertEquals(
        StopCycleOutcome.NotRunning(CycleState.Stopped),
        services.cycles.stopCycle(person, cycle),
    )
    assertEquals(
        UpdateTaskOutcome.TaskStarted,
        services.tasks.updateTask(person, task, TaskForm("Other", "Do it", listOf(repository))),
    )

    // Running it again starts nothing new
    services.cycles.runCycle(person, cycle)
    assertNotNull(services.work.claimJob(lease))
    assertNull(services.work.claimJob(lease))
  }

  @Test
  fun `someone else's cycle can't be run`() {
    val other = services.persons.personOf("other@example.com")
    assertEquals(RunCycleOutcome.NoSuchCycle, services.cycles.runCycle(other, cycle))
    assertEquals(StopCycleOutcome.NoSuchCycle, services.cycles.stopCycle(other, cycle))
  }

  @Test
  fun `a failed job comes back after a backoff, and a finished one never`() {
    createTask("First")
    createTask("Second")
    services.cycles.runCycle(person, cycle)

    val failed = assertNotNull(services.work.claimJob(lease))
    val before = Instant.now()
    services.work.failJob(failed, "boom")
    val finished = assertNotNull(services.work.claimJob(lease))
    services.work.finishJob(finished)

    assertNull(services.work.claimJob(lease))
    val due = assertNotNull(services.work.nextDueAt())
    assertTrue(due >= before.plusSeconds(29) && due <= Instant.now().plusSeconds(31), "$due")
  }

  @Test
  fun `a released job can be claimed again at once, and the old claim can't write`() {
    createTask("Task")
    services.cycles.runCycle(person, cycle)
    val first = assertNotNull(services.work.claimJob(lease))
    services.work.releaseJob(first)
    val second = assertNotNull(services.work.claimJob(lease))
    assertEquals(first.id, second.id)
    assertEquals(false, services.work.renewLease(first, lease))
    assertEquals(true, services.work.renewLease(second, lease))
  }

  @Test
  fun `backs off exponentially, up to an hour`() {
    assertEquals(Duration.ofSeconds(30), backoffAfter(0))
    assertEquals(Duration.ofMinutes(1), backoffAfter(1))
    assertEquals(Duration.ofMinutes(32), backoffAfter(6))
    assertEquals(Duration.ofHours(1), backoffAfter(7))
    assertEquals(Duration.ofHours(1), backoffAfter(100))
  }
}
