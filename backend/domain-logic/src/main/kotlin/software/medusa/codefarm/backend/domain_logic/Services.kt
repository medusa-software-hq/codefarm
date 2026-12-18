package software.medusa.codefarm.backend.domain_logic

import javax.sql.DataSource
import software.medusa.codefarm.backend.channel.ChangeHerald
import software.medusa.codefarm.backend.channel.ChangeLookout
import software.medusa.codefarm.backend.channel.JobBell
import software.medusa.codefarm.backend.storage.ApiKeyStore
import software.medusa.codefarm.backend.storage.AttemptStore
import software.medusa.codefarm.backend.storage.CiStore
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.InquiryStore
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
    val reviews: ReviewService,
    val laterWork: LaterWorkService,
    val apiKeys: ApiKeyService,
)

/** Every store, one of each. */
private class Stores {
  val cycles = CycleStore()
  val tasks = TaskStore()
  val attempts = AttemptStore()
  val repositories = RepositoryStore()
  val jobs = JobStore()
  val runs = RunStore()
  val ci = CiStore()
  val reviews = ReviewStore()
  val inquiries = InquiryStore()
  val workspaces = WorkspaceStore()
}

/** The services the worker drives, over [db] and [stores]. */
private class WorkWiring(
    val db: Database,
    val stores: Stores,
    val herald: ChangeHerald,
    val lookout: ChangeLookout,
    bell: JobBell,
) {
  val chain = with(stores) { TaskChain(tasks, attempts, runs, reviews, inquiries, jobs, bell) }
  val contexts =
      with(stores) { ContextReader(tasks, attempts, runs, workspaces, reviews, inquiries) }

  fun work() =
      with(stores) {
        WorkService(
            db,
            jobs,
            cycles,
            tasks,
            attempts,
            runs,
            repositories,
            workspaces,
            ci,
            reviews,
            chain,
            contexts,
            herald,
        )
      }

  fun laterWork() =
      with(stores) {
        LaterWorkService(
            db,
            jobs,
            cycles,
            tasks,
            attempts,
            reviews,
            inquiries,
            contexts,
            chain,
            herald,
        )
      }
}

/** Wires the services over [dataSource], announcing changes to [herald] and new jobs to [bell]. */
fun createServices(
    dataSource: DataSource,
    herald: ChangeHerald,
    lookout: ChangeLookout,
    bell: JobBell,
): Services {
  val db = Database(dataSource)
  val wiring = WorkWiring(db, Stores(), herald, lookout, bell)
  val chain = wiring.chain
  return with(wiring.stores) {
    Services(
        persons = PersonService(db, PersonStore(), cycles),
        cycles =
            CycleService(
                db,
                cycles,
                tasks,
                attempts,
                reviews,
                inquiries,
                jobs,
                chain,
                herald,
                lookout,
            ),
        tasks = TaskService(db, cycles, tasks, attempts, repositories, herald),
        repositories = RepositoryService(db, repositories),
        work = wiring.work(),
        runs = RunService(db, runs, attempts, reviews, inquiries, cycles, jobs, herald, lookout),
        ci = CiService(db, repositories, ci, herald, lookout),
        reviews = ReviewService(db, cycles, tasks, attempts, reviews, inquiries, chain, herald),
        laterWork = wiring.laterWork(),
        apiKeys = ApiKeyService(db, ApiKeyStore()),
    )
  }
}
