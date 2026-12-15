package software.medusa.codefarm.backend.worker.workspace

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SpritesWorkspacesTest {
  @Test
  fun `reads the exit code from the exec response's last frame`() {
    assertEquals(0, SpritesWorkspaces.exitCodeOf(byteArrayOf(3, 0)))
    assertEquals(200, SpritesWorkspaces.exitCodeOf(byteArrayOf(1, 65, 3, 200.toByte())))
    assertFailsWith<WorkspaceException> { SpritesWorkspaces.exitCodeOf(byteArrayOf(1, 65)) }
  }
}
