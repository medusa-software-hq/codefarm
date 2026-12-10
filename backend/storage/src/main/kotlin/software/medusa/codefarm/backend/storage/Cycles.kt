package software.medusa.codefarm.backend.storage

import java.sql.Connection
import java.util.UUID

/** How much of the task's ID names its branch: enough to tell a person's tasks apart. */
internal const val branchIdLength = 8

/** Writes what [draft] says of the task [id]. */
internal fun writeDraft(connection: Connection, id: UUID, draft: TaskDraft) {
  connection.update(
      """
      UPDATE tasks SET title = ?, description = ?, ai_review = ?, human_review = ?,
        updated_at = now()
      WHERE id = ?
      """,
      draft.title,
      draft.description,
      draft.reviews.ai,
      draft.reviews.human,
      id,
  )
  connection.update("DELETE FROM task_repositories WHERE task_id = ?", id)
  draft.repositories.forEachIndexed { position, repository ->
    connection.update(
        "INSERT INTO task_repositories (task_id, position, repository) VALUES (?, ?, ?)",
        id,
        position,
        repository,
    )
  }
}

/** The person's cycle and its state, creating one to edit if they have none. */
internal fun cycleOf(connection: Connection, owner: String): Pair<UUID, String> {
  // Two requests at once can't both create one
  connection.query("SELECT pg_advisory_xact_lock(hashtext(?))", owner) { true }
  return connection
      .query(
          "SELECT id, state FROM cycles WHERE owner = ? ORDER BY created_at DESC LIMIT 1",
          owner,
      ) {
        it.getObject("id", UUID::class.java) to it.getString("state")
      }
      .singleOrNull() ?: (newCycle(connection, owner) to "editing")
}

internal fun newCycle(connection: Connection, owner: String): UUID {
  val id = UUID.randomUUID()
  connection.update("INSERT INTO cycles (id, owner, state) VALUES (?, ?, 'editing')", id, owner)
  return id
}

/** The state of the cycle the person's task [id] is in, if they have such a task. */
internal fun cycleStateOf(connection: Connection, owner: String, id: UUID): String? =
    connection
        .query(
            """
            SELECT c.state FROM tasks t JOIN cycles c ON c.id = t.cycle_id
            WHERE t.id = ? AND t.owner = ? FOR UPDATE OF c
            """,
            id,
            owner,
        ) {
          it.getString(1)
        }
        .singleOrNull()

/** Whether the task [from] depends on the task [to], through any others, or is it. */
internal fun dependsOnTransitively(connection: Connection, from: UUID, to: UUID): Boolean =
    connection
        .query(
            """
            WITH RECURSIVE reached(id) AS (
              SELECT ?::uuid
              UNION SELECT d.depends_on FROM task_dependencies d JOIN reached r ON d.task_id = r.id
            )
            SELECT 1 FROM reached WHERE id = ?
            """,
            from,
            to,
        ) {
          true
        }
        .isNotEmpty()
