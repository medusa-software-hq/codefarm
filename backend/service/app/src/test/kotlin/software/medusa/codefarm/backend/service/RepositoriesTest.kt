package software.medusa.codefarm.backend.service

import kotlin.test.Test
import kotlin.test.assertEquals

class RepositoriesTest {
  @Test
  fun `reads the repositories a description links to, once each, in order`() {
    val description =
        """
        Fix https://github.com/acme/widget.git's build, as https://github.com/acme/tools does.
        See https://github.com/Acme/Widget/pull/3, and not src/main or acme/other.
        """

    assertEquals(listOf("acme/widget", "acme/tools"), repositoriesIn(description))
  }
}
