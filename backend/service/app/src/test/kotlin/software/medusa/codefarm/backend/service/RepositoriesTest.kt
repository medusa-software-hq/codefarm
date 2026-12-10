package software.medusa.codefarm.backend.service

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RepositoriesTest {
  @Test
  fun `takes a repository named as owner and name`() {
    for (name in listOf("acme/widget", "Acme-Labs/widget.js", "a/.github", "acme/my_repo-2")) {
      assertTrue(isRepositoryName(name), name)
    }
  }

  @Test
  fun `refuses anything else`() {
    for (name in
        listOf(
            "widget",
            "https://github.com/acme/widget",
            "acme/widget/pull/3",
            "-acme/widget",
            "acme/..",
            "acme/",
            "acme/wid get",
        )) {
      assertFalse(isRepositoryName(name), name)
    }
  }
}
