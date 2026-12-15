package software.medusa.codefarm.backend.channel

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import software.medusa.codefarm.backend.core.CycleId

class InMemoryChannelTest {
  @Test
  fun `signals on subscribing, then on each change to that cycle`() = runBlocking {
    val channel = InMemoryChannel()
    val cycle = CycleId(UUID.randomUUID())
    val other = CycleId(UUID.randomUUID())
    val signals = async { channel.watchCycle(cycle).take(2).toList() }
    repeat(3) { yield() }
    channel.announceCycleChange(other)
    channel.announceCycleChange(cycle)
    assertEquals(2, withTimeout(5_000) { signals.await() }.size)
  }

  @Test
  fun `remembers a ring nobody was waiting for`() = runBlocking {
    val bell = InMemoryJobBell()
    bell.ring()
    withTimeout(5_000) { bell.awaitRing(until = null) }
  }

  @Test
  fun `returns at the deadline without a ring`() = runBlocking {
    withTimeout(5_000) { InMemoryJobBell().awaitRing(until = Instant.now().plusMillis(50)) }
  }
}
