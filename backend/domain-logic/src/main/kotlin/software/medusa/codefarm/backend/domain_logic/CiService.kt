package software.medusa.codefarm.backend.domain_logic

import kotlinx.coroutines.flow.Flow
import software.medusa.codefarm.backend.channel.ChangeHerald
import software.medusa.codefarm.backend.channel.ChangeLookout
import software.medusa.codefarm.backend.core.CiState
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.storage.CiStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.RepositoryStore
import software.medusa.codefarm.backend.storage.StoredCiState

/** The CI state of a commit, with what GitHub said about it, as JSON. */
data class CiReport(val state: CiState, val details: String)

/** Records, reads and watches the CI state of pushed commits: for the webhook and the tools. */
class CiService
internal constructor(
    private val db: Database,
    private val repositories: RepositoryStore,
    private val ci: CiStore,
    private val herald: ChangeHerald,
    private val lookout: ChangeLookout,
) {
  /** Records what GitHub reported; false for a repository that isn't listed. */
  fun recordCiState(repository: RepositoryName, commit: CommitHash, report: CiReport): Boolean =
      db.transaction { tx ->
        val id = repositories.findRepository(tx, repository)?.id ?: return@transaction false
        if (ci.setCiState(tx, id, commit, StoredCiState(report.state, report.details))) {
          tx.afterCommit { herald.announceCiChange(commit) }
        }
        true
      }

  fun getCiState(repository: RepositoryName, commit: CommitHash): CiReport? =
      db.readSnapshot { tx ->
        repositories
            .findRepository(tx, repository)
            ?.let { ci.getCiState(tx, it.id, commit) }
            ?.let { CiReport(it.state, it.details) }
      }

  /** Emits at once, then whenever the commit's state may have changed. */
  fun watchCi(commit: CommitHash): Flow<Unit> = lookout.watchCi(commit)
}
