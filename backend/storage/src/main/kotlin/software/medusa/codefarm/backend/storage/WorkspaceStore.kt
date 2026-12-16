package software.medusa.codefarm.backend.storage

import java.time.OffsetDateTime
import java.time.ZoneOffset
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.storage.jooq.Tables.WORKSPACES

/** The link to the external VM a task's agent works in. */
data class StoredWorkspace(
    val generation: Int,
    val provider: String,
    val externalRef: String,
    val live: Boolean,
)

class WorkspaceStore {
  fun getWorkspace(tx: ReadTransaction, task: TaskId): StoredWorkspace? =
      tx.dsl.selectFrom(WORKSPACES).where(WORKSPACES.TASK_ID.eq(task.value)).fetchOne {
        StoredWorkspace(it.generation, it.provider, it.externalRef, it.state == "live")
      }

  /** Records the task's workspace, replacing the one before, if any. */
  fun setWorkspace(tx: Transaction, task: TaskId, workspace: StoredWorkspace) {
    val state = if (workspace.live) "live" else "collected"
    val now = OffsetDateTime.now(ZoneOffset.UTC)
    tx.dsl
        .insertInto(WORKSPACES)
        .set(WORKSPACES.ID, newUuid())
        .set(WORKSPACES.TASK_ID, task.value)
        .set(WORKSPACES.GENERATION, workspace.generation)
        .set(WORKSPACES.PROVIDER, workspace.provider)
        .set(WORKSPACES.EXTERNAL_REF, workspace.externalRef)
        .set(WORKSPACES.STATE, state)
        .onConflict(WORKSPACES.TASK_ID)
        .doUpdate()
        .set(WORKSPACES.GENERATION, workspace.generation)
        .set(WORKSPACES.PROVIDER, workspace.provider)
        .set(WORKSPACES.EXTERNAL_REF, workspace.externalRef)
        .set(WORKSPACES.STATE, state)
        .set(WORKSPACES.UPDATED_AT, now)
        .execute()
  }
}
