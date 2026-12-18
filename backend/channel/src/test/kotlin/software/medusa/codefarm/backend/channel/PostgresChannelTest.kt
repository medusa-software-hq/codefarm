package software.medusa.codefarm.backend.channel

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.TaskRunId
import software.medusa.codefarm.backend.storage.TestDatabase

class PostgresChannelTest {
  private val database = TestDatabase.create()

  /** A process' channel over the shared database, listening once it returns. */
  private suspend fun process(): PostgresChannel {
    val channel = PostgresChannel(database) { database.connection }
    // Its first ring says it listens
    withTimeout(10_000) { channel.awaitRing(until = null) }
    return channel
  }

  @Test
  fun `another process hears a cycle change`() = runBlocking {
    process().use { api ->
      process().use { worker ->
        val cycle = CycleId(UUID.randomUUID())
        val signals = async { api.watchCycle(cycle).take(2).toList() }
        delay(200)
        worker.announceRunChange(TaskRunId(UUID.randomUUID()))
        worker.announceCycleChange(cycle)
        assertEquals(2, withTimeout(10_000) { signals.await() }.size)
      }
    }
  }

  @Test
  fun `another process' ring wakes the worker`() = runBlocking {
    process().use { worker ->
      process().use { api ->
        api.ring()
        withTimeout(10_000) { worker.awaitRing(until = null) }
      }
    }
  }

  @Test
  fun `a watcher signals on subscribing`() = runBlocking {
    process().use { withTimeout(10_000) { it.watchCycle(CycleId(UUID.randomUUID())).first() } }
  }
}
