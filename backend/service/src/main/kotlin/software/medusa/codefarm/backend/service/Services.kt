package software.medusa.codefarm.backend.service

import javax.sql.DataSource
import software.medusa.codefarm.backend.channel.ChangeHerald
import software.medusa.codefarm.backend.channel.ChangeLookout
import software.medusa.codefarm.backend.channel.JobBell
import software.medusa.codefarm.backend.storage.AttemptStore
import software.medusa.codefarm.backend.storage.CiStore
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.JobStore
import software.medusa.codefarm.backend.storage.PersonStore
import software.medusa.codefarm.backend.storage.RepositoryStore
import software.medusa.codefarm.backend.storage.ReviewStore
import software.medusa.codefarm.backend.storage.RunStore
import software.medusa.codefarm.backend.storage.TaskStore
import software.medusa.codefarm.backend.storage.WorkspaceStore

/** Every service, wired over one database and one channel. */
class Services(
    val persons: PersonService,
    val cycles: CycleService,
    val tasks: TaskService,
    val repositories: RepositoryService,
    val work: WorkService,
    val runs: RunService,
    val ci: CiService,
)

/** Wires the services over [dataSource], announcing changes to [herald] and new jobs to [bell]. */
fun createServices(
    dataSource: DataSource,
    herald: ChangeHerald,
    lookout: ChangeLookout,
    bell: JobBell,
): Services {
  val db = Database(dataSource)
  val cycleStore = CycleStore()
  val taskStore = TaskStore()
  val attemptStore = AttemptStore()
  val repositoryStore = RepositoryStore()
  val jobStore = JobStore()
  val runStore = RunStore()
  val ciStore = CiStore()
  val reviewStore = ReviewStore()
  val chain = TaskChain(taskStore, attemptStore, runStore, reviewStore, jobStore, bell)
  return Services(
      persons = PersonService(db, PersonStore(), cycleStore),
      cycles =
          CycleService(
              db,
              cycleStore,
              taskStore,
              attemptStore,
              reviewStore,
              jobStore,
              chain,
              herald,
              lookout,
          ),
      tasks = TaskService(db, cycleStore, taskStore, attemptStore, repositoryStore, herald),
      repositories = RepositoryService(db, repositoryStore),
      work =
          WorkService(
              db,
              jobStore,
              cycleStore,
              taskStore,
              attemptStore,
              runStore,
              repositoryStore,
              WorkspaceStore(),
              ciStore,
              reviewStore,
              chain,
              herald,
          ),
      runs =
          RunService(
              db,
              runStore,
              attemptStore,
              reviewStore,
              cycleStore,
              jobStore,
              herald,
              lookout,
          ),
      ci = CiService(db, repositoryStore, ciStore, herald, lookout),
  )
}
