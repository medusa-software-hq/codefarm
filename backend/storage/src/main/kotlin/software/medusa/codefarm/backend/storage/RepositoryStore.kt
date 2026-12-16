package software.medusa.codefarm.backend.storage

import java.util.UUID
import org.jooq.Record3
import org.jooq.impl.DSL
import software.medusa.codefarm.backend.core.RepositoryId
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.storage.jooq.Tables.CYCLES
import software.medusa.codefarm.backend.storage.jooq.Tables.REPOSITORIES
import software.medusa.codefarm.backend.storage.jooq.Tables.TASKS
import software.medusa.codefarm.backend.storage.jooq.Tables.TASK_REPOSITORIES

/** A repository of the global list, as stored. */
data class StoredRepository(
    val id: RepositoryId,
    val name: RepositoryName,
    /** Whether a task that wasn't published, of a cycle that isn't past, works on it. */
    val inUse: Boolean,
)

/** The global list of repositories Codefarm's token reaches. */
class RepositoryStore {
  private val inUse =
      DSL.exists(
          DSL.selectOne()
              .from(TASK_REPOSITORIES)
              .join(TASKS)
              .on(TASKS.ID.eq(TASK_REPOSITORIES.TASK_ID))
              .join(CYCLES)
              .on(CYCLES.ID.eq(TASKS.CYCLE_ID))
              .where(
                  TASK_REPOSITORIES.REPOSITORY_ID.eq(REPOSITORIES.ID),
                  TASK_REPOSITORIES.PUBLISHED_AT.isNull,
                  CYCLES.STATE.ne(CycleStateColumns.past),
              )
      )

  /** The listed repositories, by name. */
  fun listRepositories(tx: ReadTransaction): List<StoredRepository> =
      tx.dsl
          .select(REPOSITORIES.ID, REPOSITORIES.NAME, inUse)
          .from(REPOSITORIES)
          .where(REPOSITORIES.REMOVED_AT.isNull)
          .orderBy(DSL.lower(REPOSITORIES.NAME))
          .fetch { it.toStoredRepository() }

  /** The listed repository named [name], whatever its case. */
  fun findRepository(tx: ReadTransaction, name: RepositoryName): StoredRepository? =
      tx.dsl
          .select(REPOSITORIES.ID, REPOSITORIES.NAME, inUse)
          .from(REPOSITORIES)
          .where(
              DSL.lower(REPOSITORIES.NAME).eq(name.value.lowercase()),
              REPOSITORIES.REMOVED_AT.isNull,
          )
          .fetchOne { it.toStoredRepository() }

  /**
   * Lists the repository, or lists again one that was taken off; null if it is listed, whatever its
   * case.
   */
  fun insertRepository(tx: Transaction, name: RepositoryName): RepositoryId? {
    val existing =
        tx.dsl
            .select(REPOSITORIES.ID, REPOSITORIES.REMOVED_AT)
            .from(REPOSITORIES)
            .where(DSL.lower(REPOSITORIES.NAME).eq(name.value.lowercase()))
            .forUpdate()
            .fetchOne()
    if (existing != null) {
      if (existing.value2() == null) return null
      tx.dsl
          .update(REPOSITORIES)
          .setNull(REPOSITORIES.REMOVED_AT)
          .set(REPOSITORIES.NAME, name.value)
          .where(REPOSITORIES.ID.eq(existing.value1()))
          .execute()
      return RepositoryId(existing.value1())
    }

    val id = RepositoryId(newUuid())
    val inserted =
        tx.dsl
            .insertInto(REPOSITORIES)
            .set(REPOSITORIES.ID, id.value)
            .set(REPOSITORIES.NAME, name.value)
            .onConflictDoNothing()
            .execute()
    return if (inserted == 0) null else id
  }

  /** Takes the repository off the list; tasks that worked on it still name it. */
  fun removeRepository(tx: Transaction, id: RepositoryId) {
    tx.dsl
        .update(REPOSITORIES)
        .set(REPOSITORIES.REMOVED_AT, DSL.currentOffsetDateTime())
        .where(REPOSITORIES.ID.eq(id.value))
        .execute()
  }

  private fun Record3<UUID, String, Boolean>.toStoredRepository() =
      StoredRepository(RepositoryId(value1()), RepositoryName(value2()), value3())
}
