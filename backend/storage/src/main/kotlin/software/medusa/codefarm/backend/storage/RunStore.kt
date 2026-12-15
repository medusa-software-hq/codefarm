package software.medusa.codefarm.backend.storage

import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.Json
import org.jooq.JSONB
import org.jooq.impl.DSL
import software.medusa.codefarm.backend.core.RunItem
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.storage.jooq.Tables.RUNS
import software.medusa.codefarm.backend.storage.jooq.Tables.RUN_ITEMS

/** A saved step of a run, at its run-local [index]. */
data class StoredRunItem(val index: Int, val item: RunItem, val createdAt: Instant)

/** Runs: bounded loops of model and tool calls, which their owners link to. */
class RunStore {
  /** Adds an empty run, for an owner to link to. */
  fun insertRun(tx: Transaction): UUID {
    val id = newUuid()
    tx.dsl.insertInto(RUNS).set(RUNS.ID, id).execute()
    return id
  }

  /** The generation of the workspace the run last worked in; null before it used one. */
  fun getWorkspaceGeneration(tx: ReadTransaction, id: UUID): Int? =
      tx.dsl.select(RUNS.WORKSPACE_GENERATION).from(RUNS).where(RUNS.ID.eq(id)).fetchOne()?.value1()

  fun setWorkspaceGeneration(tx: Transaction, id: UUID, generation: Int) {
    tx.dsl.update(RUNS).set(RUNS.WORKSPACE_GENERATION, generation).where(RUNS.ID.eq(id)).execute()
  }

  /** The run's items after [afterIndex], in order. */
  fun listItems(tx: ReadTransaction, id: UUID, afterIndex: Int = -1): List<StoredRunItem> =
      tx.dsl
          .selectFrom(RUN_ITEMS)
          .where(RUN_ITEMS.RUN_ID.eq(id), RUN_ITEMS.INDEX.gt(afterIndex))
          .orderBy(RUN_ITEMS.INDEX)
          .fetch {
            StoredRunItem(
                it.index,
                json.decodeFromString(RunItem.serializer(), it.item.data()),
                it.createdAt.toInstant(),
            )
          }

  /** Adds [items] after the run's last; the caller holds what makes it the only writer. */
  fun appendItems(tx: Transaction, id: UUID, items: List<RunItem>) {
    if (items.isEmpty()) return
    val last =
        tx.dsl
            .select(DSL.max(RUN_ITEMS.INDEX))
            .from(RUN_ITEMS)
            .where(RUN_ITEMS.RUN_ID.eq(id))
            .fetchOne()
            ?.value1() ?: -1
    items.forEachIndexed { offset, item ->
      tx.dsl
          .insertInto(RUN_ITEMS)
          .set(RUN_ITEMS.RUN_ID, id)
          .set(RUN_ITEMS.INDEX, last + 1 + offset)
          .set(RUN_ITEMS.ITEM, JSONB.valueOf(json.encodeToString(RunItem.serializer(), item)))
          .execute()
    }
  }

  private companion object {
    val json = Json { ignoreUnknownKeys = true }
  }
}
