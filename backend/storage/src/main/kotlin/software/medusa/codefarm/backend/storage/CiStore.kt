package software.medusa.codefarm.backend.storage

import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.jooq.JSONB
import software.medusa.codefarm.backend.core.CiState
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.RepositoryId
import software.medusa.codefarm.backend.storage.jooq.Tables.COMMIT_CI_STATES

/** The latest CI state of a pushed commit, with what GitHub said about it, as JSON. */
data class StoredCiState(val state: CiState, val details: String)

/** The CI states of the commits Codefarm pushed, as GitHub last reported them. */
class CiStore {
  fun getCiState(
      tx: ReadTransaction,
      repository: RepositoryId,
      commit: CommitHash,
  ): StoredCiState? =
      tx.dsl
          .selectFrom(COMMIT_CI_STATES)
          .where(
              COMMIT_CI_STATES.REPOSITORY_ID.eq(repository.value),
              COMMIT_CI_STATES.COMMIT.eq(commit.value),
          )
          .fetchOne { StoredCiState(ciStateOf(it.state), it.details.data()) }

  /** Records the commit's state; false if it was already that, with the same details. */
  fun setCiState(
      tx: Transaction,
      repository: RepositoryId,
      commit: CommitHash,
      state: StoredCiState,
  ): Boolean {
    if (getCiState(tx, repository, commit) == state) return false
    tx.dsl
        .insertInto(COMMIT_CI_STATES)
        .set(COMMIT_CI_STATES.REPOSITORY_ID, repository.value)
        .set(COMMIT_CI_STATES.COMMIT, commit.value)
        .set(COMMIT_CI_STATES.STATE, state.state.toColumn())
        .set(COMMIT_CI_STATES.DETAILS, JSONB.valueOf(state.details))
        .onConflict(COMMIT_CI_STATES.REPOSITORY_ID, COMMIT_CI_STATES.COMMIT)
        .doUpdate()
        .set(COMMIT_CI_STATES.STATE, state.state.toColumn())
        .set(COMMIT_CI_STATES.DETAILS, JSONB.valueOf(state.details))
        .set(COMMIT_CI_STATES.UPDATED_AT, OffsetDateTime.now(ZoneOffset.UTC))
        .execute()
    return true
  }
}

private fun CiState.toColumn() =
    when (this) {
      CiState.Pending -> "pending"
      CiState.Success -> "success"
      CiState.Failure -> "failure"
    }

private fun ciStateOf(column: String) =
    when (column) {
      "pending" -> CiState.Pending
      "success" -> CiState.Success
      "failure" -> CiState.Failure
      else -> error("Unknown CI state $column")
    }
