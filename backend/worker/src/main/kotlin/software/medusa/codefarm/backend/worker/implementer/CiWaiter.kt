package software.medusa.codefarm.backend.worker.implementer

import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import software.medusa.codefarm.backend.core.CiState
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.domain_logic.CiReport
import software.medusa.codefarm.backend.domain_logic.CiService
import software.medusa.codefarm.backend.worker.github.CodeHost

/**
 * Waits for CI on pushed commits. Each signal makes it read the state again, and it also asks
 * GitHub directly now and then, in case a webhook got lost; so repeating it after a restart is
 * safe.
 */
class CiWaiter(
    private val codeHost: CodeHost,
    private val ci: CiService,
    private val limits: AttemptLimits,
) {
  /** Waits until every commit has a result, or a limit passes, and says how it stands. */
  suspend fun waitForCi(pushed: Map<RepositoryName, CommitHash>): String {
    val started = TimeSource.Monotonic.markNow()
    while (true) {
      val reports = pushed.mapValues { (repository, commit) -> refresh(repository, commit) }
      val pending = reports.filterValues { it.state == CiState.Pending }
      val silent = pending.filterValues { it.details == noChecks }.keys
      val waited = started.elapsedNow()
      val timedOut = waited >= limits.ciWait
      val givenUpOnSilent =
          silent.isNotEmpty() && silent == pending.keys && waited >= limits.noCiAfter
      if (pending.isEmpty() || timedOut || givenUpOnSilent) {
        return describe(reports, timedOut, silent)
      }
      val signals =
          merge(*pending.keys.map { ci.watchCi(pushed.getValue(it)).drop(1) }.toTypedArray())
      withTimeoutOrNull(limits.ciPollInterval) { signals.first() }
    }
  }

  private suspend fun refresh(repository: RepositoryName, commit: CommitHash) =
      withContext(Dispatchers.IO) {
        codeHost.ciState(repository, commit).also { ci.recordCiState(repository, commit, it) }
      }

  private fun describe(
      reports: Map<RepositoryName, CiReport>,
      timedOut: Boolean,
      silent: Set<RepositoryName>,
  ): String = buildString {
    reports.forEach { (repository, report) ->
      append("`${repository.value}`: ${report.state.name.lowercase()}")
      if (repository in silent) append(", with no check reported at all")
      appendLine()
      appendLine(report.details)
    }
    if (timedOut) {
      appendLine(
          "CI didn't finish within ${limits.ciWait.inWholeMinutes} minutes. Call waitForCi again " +
              "to keep waiting or, if it's stuck for a reason outside the task, submit with " +
              "ignoreCi."
      )
    } else if (silent.isNotEmpty()) {
      appendLine(
          "No check reported for ${limits.noCiAfter.inWholeMinutes} minutes on the commits with " +
              "none. If those repositories have no CI, submit with ignoreCi and say so."
      )
    }
  }

  private companion object {
    const val noChecks = """{"checks":[]}"""
  }
}
