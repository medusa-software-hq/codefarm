package software.medusa.codefarm.backend.service

import javax.sql.DataSource
import software.medusa.codefarm.backend.channel.ChangeHerald
import software.medusa.codefarm.backend.channel.ChangeLookout
import software.medusa.codefarm.backend.storage.AttemptStore
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.PersonStore
import software.medusa.codefarm.backend.storage.RepositoryStore
import software.medusa.codefarm.backend.storage.TaskStore

/** Every service, wired over one database and one channel. */
class Services(
    val persons: PersonService,
    val cycles: CycleService,
    val tasks: TaskService,
    val repositories: RepositoryService,
)

/** Wires the services over [dataSource], announcing changes to [herald]. */
fun createServices(dataSource: DataSource, herald: ChangeHerald, lookout: ChangeLookout): Services {
  val db = Database(dataSource)
  val cycleStore = CycleStore()
  val taskStore = TaskStore()
  val attemptStore = AttemptStore()
  val repositoryStore = RepositoryStore()
  return Services(
      persons = PersonService(db, PersonStore(), cycleStore),
      cycles = CycleService(db, cycleStore, taskStore, attemptStore, herald, lookout),
      tasks = TaskService(db, cycleStore, taskStore, attemptStore, repositoryStore, herald),
      repositories = RepositoryService(db, repositoryStore),
  )
}
