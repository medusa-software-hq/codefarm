package software.medusa.codefarm.backend.storage

import org.jooq.Record
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.PersonId
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.storage.jooq.Tables.CYCLES
import software.medusa.codefarm.backend.storage.jooq.Tables.TASKS

/** A cycle, as stored. */
data class StoredCycle(
    val id: CycleId,
    val owner: PersonId,
    /** Where it is in its owner's sequence, from 1. */
    val position: Int,
    val state: CycleState,
)

/** People's cycles. */
class CycleStore {
  fun getCycle(tx: ReadTransaction, id: CycleId): StoredCycle? =
      tx.dsl.selectFrom(CYCLES).where(CYCLES.ID.eq(id.value)).fetchOne { it.toStoredCycle() }

  /**
   * The cycle, locked until the transaction ends: every write that moves a chain takes it first.
   */
  fun lockCycle(tx: Transaction, id: CycleId): StoredCycle? =
      tx.dsl.selectFrom(CYCLES).where(CYCLES.ID.eq(id.value)).forUpdate().fetchOne {
        it.toStoredCycle()
      }

  /** The cycle of the task, locked as [lockCycle] does. */
  /** The cycle the task is in; null if the task is gone. */
  fun findCycleOfTask(tx: ReadTransaction, id: TaskId): CycleId? =
      tx.dsl
          .select(TASKS.CYCLE_ID)
          .from(TASKS)
          .where(TASKS.ID.eq(id.value))
          .fetchOne()
          ?.value1()
          ?.let(::CycleId)

  fun lockCycleOf(tx: Transaction, id: TaskId): StoredCycle? =
      tx.dsl
          .select(CYCLES.asterisk())
          .from(CYCLES)
          .join(TASKS)
          .on(TASKS.CYCLE_ID.eq(CYCLES.ID))
          .where(TASKS.ID.eq(id.value))
          .forUpdate()
          .of(CYCLES)
          .fetchOne { it.toStoredCycle() }

  /** The person's cycles, in order. */
  fun listCycles(tx: ReadTransaction, owner: PersonId): List<StoredCycle> =
      tx.dsl
          .selectFrom(CYCLES)
          .where(CYCLES.OWNER_ID.eq(owner.value))
          .orderBy(CYCLES.POSITION)
          .fetch { it.toStoredCycle() }

  /**
   * The person's cycles, in order, locked as [lockCycle] does; for changes to the sequence, like
   * starting the next cycle.
   */
  fun lockCycles(tx: Transaction, owner: PersonId): List<StoredCycle> =
      tx.dsl
          .selectFrom(CYCLES)
          .where(CYCLES.OWNER_ID.eq(owner.value))
          .orderBy(CYCLES.POSITION)
          .forUpdate()
          .fetch { it.toStoredCycle() }

  /** Adds a cycle at [position] of the person's sequence. */
  fun insertCycle(tx: Transaction, owner: PersonId, position: Int, state: CycleState): CycleId {
    val id = CycleId(newUuid())
    tx.dsl
        .insertInto(CYCLES)
        .set(CYCLES.ID, id.value)
        .set(CYCLES.OWNER_ID, owner.value)
        .set(CYCLES.POSITION, position)
        .set(CYCLES.STATE, state.toColumn())
        .execute()
    return id
  }

  fun setState(tx: Transaction, id: CycleId, state: CycleState) {
    tx.dsl
        .update(CYCLES)
        .set(CYCLES.STATE, state.toColumn())
        .where(CYCLES.ID.eq(id.value))
        .execute()
  }

  /** Deletes the cycle, with its tasks. */
  fun deleteCycle(tx: Transaction, id: CycleId) {
    tx.dsl.deleteFrom(CYCLES).where(CYCLES.ID.eq(id.value)).execute()
  }

  /** Moves the cycles after [position] one place back, after the one there was deleted. */
  fun closeGap(tx: Transaction, owner: PersonId, position: Int) {
    // Each moves into the place the one before it left, in order, so positions stay unique
    tx.dsl
        .select(CYCLES.ID)
        .from(CYCLES)
        .where(CYCLES.OWNER_ID.eq(owner.value), CYCLES.POSITION.gt(position))
        .orderBy(CYCLES.POSITION)
        .fetch(CYCLES.ID)
        .forEach { id ->
          tx.dsl
              .update(CYCLES)
              .set(CYCLES.POSITION, CYCLES.POSITION.minus(1))
              .where(CYCLES.ID.eq(id))
              .execute()
        }
  }

  private fun Record.toStoredCycle() =
      StoredCycle(
          id = CycleId(get(CYCLES.ID)),
          owner = PersonId(get(CYCLES.OWNER_ID)),
          position = get(CYCLES.POSITION),
          state = cycleStateOf(get(CYCLES.STATE)),
      )
}

/** The `cycles.state` values that queries name. */
internal object CycleStateColumns {
  const val past = "past"
  const val running = "running"
}

internal fun CycleState.toColumn(): String =
    when (this) {
      CycleState.Past -> "past"
      CycleState.Stopped -> "stopped"
      CycleState.Running -> "running"
      CycleState.Done -> "done"
      CycleState.Draft -> "draft"
    }

internal fun cycleStateOf(column: String): CycleState =
    CycleState.entries.single { it.toColumn() == column }
