package software.medusa.codefarm.backend.storage

import java.util.UUID
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.storage.jooq.Tables.RUNS

/** Runs: bounded loops of model and tool calls, which their owners link to. */
class RunStore {
  /** Adds an empty run, for an owner to link to. */
  fun insertRun(tx: Transaction): UUID {
    val id = newUuid()
    tx.dsl.insertInto(RUNS).set(RUNS.ID, id).execute()
    return id
  }
}
