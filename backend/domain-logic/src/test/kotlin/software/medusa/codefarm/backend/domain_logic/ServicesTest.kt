package software.medusa.codefarm.backend.domain_logic

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import software.medusa.codefarm.backend.channel.InMemoryChannel
import software.medusa.codefarm.backend.channel.InMemoryJobBell
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.storage.TestDatabase

class ServicesTest {
  private val channel = InMemoryChannel()
  private val services = createServices(TestDatabase.create(), channel, channel, InMemoryJobBell())
  private val person = services.persons.personOf("someone@example.com")
  private val repository = RepositoryName("medusa-software-hq/codefarm")

  init {
    services.repositories.addRepository(repository)
  }

  private fun currentCycle() = services.cycles.summarizeCycles(person).single { it.state.isCurrent }

  private fun createTask(title: String = "", spec: String = "Do it") =
      assertIs<CreateTaskOutcome.Created>(
              services.tasks.createTask(
                  person,
                  currentCycle().id,
                  TaskForm(title, spec, listOf(repository)),
              )
          )
          .id

  @Test
  fun `gives someone new a current cycle to plan in`() {
    val summaries = services.cycles.summarizeCycles(person)
    assertEquals(listOf(CycleState.Stopped), summaries.map { it.state })
    assertEquals(person, services.persons.personOf("someone@example.com"))
  }

  @Test
  fun `adds tasks, titled after their spec if left untitled`() {
    val id = createTask(spec = "# Fix the login\n\nIt fails on Safari.")
    val dump =
        assertIs<DumpCycleOutcome.Dumped>(services.cycles.dumpCycle(person, currentCycle().id)).dump
    val task = dump.taskDumpById.getValue(id)
    assertEquals("Fix the login", task.definition.title)
    assertEquals(listOf(repository), task.definition.repositories)
    assertEquals(TaskStage.Draft, task.stage)
    assertEquals(null, task.executionDump)
  }

  @Test
  fun `refuses repositories that aren't listed`() {
    val outcome =
        services.tasks.createTask(
            person,
            currentCycle().id,
            TaskForm("", "Do it", listOf(RepositoryName("someone/else"))),
        )
    assertEquals(
        CreateTaskOutcome.InvalidForm(
            TaskFormProblem.UnknownRepository(RepositoryName("someone/else"))
        ),
        outcome,
    )
  }

  @Test
  fun `connects tasks, but never into a loop`() {
    val first = createTask("First")
    val second = createTask("Second")
    assertEquals(
        SetTaskDependenciesOutcome.Set,
        services.tasks.setTaskDependencies(person, second, listOf(first)),
    )
    assertEquals(
        SetTaskDependenciesOutcome.WouldCycle,
        services.tasks.setTaskDependencies(person, first, listOf(second)),
    )
    assertEquals(
        SetTaskDependenciesOutcome.NoSuchDependency(TaskId(UUID(0, 0))),
        services.tasks.setTaskDependencies(person, first, listOf(TaskId(UUID(0, 0)))),
    )
  }

  @Test
  fun `hides other people's cycles and tasks`() {
    val task = createTask()
    val other = services.persons.personOf("other@example.com")
    assertEquals(DumpCycleOutcome.NoSuchCycle, services.cycles.dumpCycle(other, currentCycle().id))
    assertEquals(DeleteTaskOutcome.NoSuchTask, services.tasks.deleteTask(other, task))
  }

  @Test
  fun `starts the next cycle from the first draft`() {
    val first = currentCycle().id
    val draft = services.cycles.createCycle(person)
    assertEquals(StartNextCycleOutcome.Started(draft), services.cycles.startNextCycle(person))
    assertEquals(
        listOf(first to CycleState.Past, draft to CycleState.Stopped),
        services.cycles.summarizeCycles(person).map { it.id to it.state },
    )
    // Past cycles can't change
    assertIs<CreateTaskOutcome.CycleNotEditable>(
        services.tasks.createTask(person, first, TaskForm("", "Do it", listOf(repository)))
    )
  }

  @Test
  fun `deletes only drafts`() {
    val draft = services.cycles.createCycle(person)
    assertIs<DeleteCycleOutcome.NotDraft>(services.cycles.deleteCycle(person, currentCycle().id))
    assertEquals(DeleteCycleOutcome.Deleted, services.cycles.deleteCycle(person, draft))
  }

  @Test
  fun `keeps repositories in use on the list`() {
    createTask()
    assertTrue(services.repositories.dumpRepositories().single().inUse)
    assertEquals(RemoveRepositoryOutcome.InUse, services.repositories.removeRepository(repository))
  }

  @Test
  fun `lists a repository again after it was taken off`() {
    val other = RepositoryName("medusa-software-hq/other")
    assertEquals(AddRepositoryOutcome.Added, services.repositories.addRepository(other))
    assertEquals(
        AddRepositoryOutcome.AlreadyAdded,
        services.repositories.addRepository(RepositoryName("Medusa-Software-HQ/Other")),
    )
    assertEquals(RemoveRepositoryOutcome.Removed, services.repositories.removeRepository(other))
    assertEquals(AddRepositoryOutcome.Added, services.repositories.addRepository(other))
  }
}
