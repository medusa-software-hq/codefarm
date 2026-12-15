package software.medusa.codefarm.backend.storage

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import software.medusa.codefarm.backend.core.LeaseLostException
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.core.WorkJob

class JobStoreTest {
  private val database = Database(TestDatabase.create())
  private val jobs = JobStore(maxTries = 2)
  private val lease = Duration.ofMinutes(2)
  private val job = WorkJob.PublishJob(TaskId(UUID.randomUUID()))

  private fun claim() = database.transaction { jobs.claim(it, lease) }

  @Test
  fun `a job failed past the limit is stuck, and never claimed again`() {
    val id = database.transaction { jobs.enqueue(it, job) }
    repeat(2) {
      val claim = assertNotNull(claim())
      assertEquals(it, claim.tries)
      database.transaction { tx -> jobs.fail(tx, claim, "boom $it", Instant.now().minusSeconds(1)) }
    }
    assertNull(claim())
    assertNull(database.readSnapshot { jobs.nextDueAt(it) })
    assertEquals(
        listOf(StoredStuckJob(id, job, "boom 1")),
        database.readSnapshot { jobs.listStuckJobs(it) },
    )
  }

  @Test
  fun `an expired lease lets another worker claim the job, and the first can't finish it`() {
    database.transaction { jobs.enqueue(it, job) }
    val first = assertNotNull(database.transaction { jobs.claim(it, Duration.ofMillis(1)) })
    Thread.sleep(leaseWaitMillis)
    val second = assertNotNull(claim())
    assertEquals(first.id, second.id)
    assertFailsWith<LeaseLostException> { database.transaction { jobs.finish(it, first) } }
    database.transaction { jobs.finish(it, second) }
    assertNull(claim())
  }

  @Test
  fun `the next due time is the earliest lease or retry`() {
    database.transaction { jobs.enqueue(it, job) }
    val claim = assertNotNull(claim())
    val due = assertNotNull(database.readSnapshot { jobs.nextDueAt(it) })
    assertEquals(true, due > Instant.now().plus(lease).minusSeconds(5))
    database.transaction { jobs.fail(it, claim, "boom", Instant.now().plusSeconds(10)) }
    val retry = assertNotNull(database.readSnapshot { jobs.nextDueAt(it) })
    assertEquals(true, retry < Instant.now().plusSeconds(11))
  }

  private companion object {
    const val leaseWaitMillis = 50L
  }
}
