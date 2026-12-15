package software.medusa.codefarm.backend.storage

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.jooq.exception.DataAccessException
import software.medusa.codefarm.backend.storage.jooq.Tables.ATTEMPTS
import software.medusa.codefarm.backend.storage.jooq.Tables.CYCLES
import software.medusa.codefarm.backend.storage.jooq.Tables.PERSONS
import software.medusa.codefarm.backend.storage.jooq.Tables.RUNS
import software.medusa.codefarm.backend.storage.jooq.Tables.TASKS

/** The schema's own guarantees, which services rely on. */
class SchemaTest {
  private val database = Database(TestDatabase.create())

  private fun Transaction.person(): UUID =
      UUID.randomUUID().also {
        dsl.insertInto(PERSONS).set(PERSONS.ID, it).set(PERSONS.EMAIL, "$it@example.com").execute()
      }

  private fun Transaction.cycle(owner: UUID, position: Int, state: String): UUID =
      UUID.randomUUID().also {
        dsl.insertInto(CYCLES)
            .set(CYCLES.ID, it)
            .set(CYCLES.OWNER_ID, owner)
            .set(CYCLES.POSITION, position)
            .set(CYCLES.STATE, state)
            .execute()
      }

  private fun Transaction.task(cycle: UUID): UUID =
      UUID.randomUUID().also {
        dsl.insertInto(TASKS)
            .set(TASKS.ID, it)
            .set(TASKS.CYCLE_ID, cycle)
            .set(TASKS.TITLE, "Task")
            .set(TASKS.SPEC, "Do it")
            .set(TASKS.BRANCH, "task")
            .execute()
      }

  private fun Transaction.attempt(task: UUID): UUID {
    val run = UUID.randomUUID()
    dsl.insertInto(RUNS).set(RUNS.ID, run).execute()
    return UUID.randomUUID().also {
      dsl.insertInto(ATTEMPTS)
          .set(ATTEMPTS.ID, it)
          .set(ATTEMPTS.TASK_ID, task)
          .set(ATTEMPTS.RUN_ID, run)
          .execute()
    }
  }

  @Test
  fun `keeps one current cycle per person`() {
    val owner = database.transaction { tx -> tx.person() }
    database.transaction { tx ->
      tx.cycle(owner, 1, "past")
      tx.cycle(owner, 2, "running")
      tx.cycle(owner, 3, "draft")
    }
    assertFailsWith<DataAccessException> {
      database.transaction { tx -> tx.cycle(owner, 4, "stopped") }
    }
  }

  @Test
  fun `keeps one initial and one pending attempt per task`() {
    val task = database.transaction { tx -> tx.task(tx.cycle(tx.person(), 1, "running")) }
    database.transaction { tx -> tx.attempt(task) }
    assertFailsWith<DataAccessException> { database.transaction { tx -> tx.attempt(task) } }
  }

  @Test
  fun `runs after-commit actions only once committed`() {
    val ran = mutableListOf<String>()
    database.transaction { tx -> tx.afterCommit { ran += "committed" } }
    runCatching {
      database.transaction { tx ->
        tx.afterCommit { ran += "rolled back" }
        error("fails")
      }
    }
    assertEquals(listOf("committed"), ran)
  }

  @Test
  fun `reads a snapshot`() {
    val count = database.readSnapshot { tx -> tx.dsl.fetchCount(PERSONS) }
    assertEquals(0, count)
  }
}
