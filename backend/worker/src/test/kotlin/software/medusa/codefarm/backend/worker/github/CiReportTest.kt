package software.medusa.codefarm.backend.worker.github

import kotlin.test.Test
import kotlin.test.assertEquals
import software.medusa.codefarm.backend.core.CiState

class CiReportTest {
  private fun check(state: CiState) = Check("check", state, null)

  @Test
  fun `a commit is green only when every check passed, and pending with none`() {
    assertEquals(CiState.Pending, reportOf(emptyList()).state)
    assertEquals(CiState.Success, reportOf(listOf(check(CiState.Success))).state)
    assertEquals(
        CiState.Pending,
        reportOf(listOf(check(CiState.Success), check(CiState.Pending))).state,
    )
    assertEquals(
        CiState.Failure,
        reportOf(listOf(check(CiState.Pending), check(CiState.Failure))).state,
    )
    assertEquals("""{"checks":[]}""", reportOf(emptyList()).details)
  }
}
