package software.medusa.codefarm.backend.domain_logic

import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.RepositoryStore

sealed interface AddRepositoryOutcome {
  data object Added : AddRepositoryOutcome

  data object AlreadyAdded : AddRepositoryOutcome
}

sealed interface RemoveRepositoryOutcome {
  data object Removed : RemoveRepositoryOutcome

  data object NoSuchRepository : RemoveRepositoryOutcome

  /** A task that wasn't published works on it. */
  data object InUse : RemoveRepositoryOutcome
}

/**
 * Codefarm's global list of repositories, one for everyone, as it reaches GitHub with one token.
 */
class RepositoryService(private val db: Database, private val repositories: RepositoryStore) {
  fun dumpRepositories(): List<RepositoryDump> = db.readSnapshot { tx ->
    repositories.listRepositories(tx).map { RepositoryDump(it.name, it.inUse) }
  }

  fun addRepository(name: RepositoryName): AddRepositoryOutcome = db.transaction { tx ->
    if (repositories.insertRepository(tx, name) == null) AddRepositoryOutcome.AlreadyAdded
    else AddRepositoryOutcome.Added
  }

  /** Takes a repository off the list, unless a task that wasn't published works on it. */
  fun removeRepository(name: RepositoryName): RemoveRepositoryOutcome = db.transaction { tx ->
    val repository = repositories.findRepository(tx, name)
    when {
      repository == null -> RemoveRepositoryOutcome.NoSuchRepository
      repository.inUse -> RemoveRepositoryOutcome.InUse
      else -> {
        repositories.removeRepository(tx, repository.id)
        RemoveRepositoryOutcome.Removed
      }
    }
  }
}
