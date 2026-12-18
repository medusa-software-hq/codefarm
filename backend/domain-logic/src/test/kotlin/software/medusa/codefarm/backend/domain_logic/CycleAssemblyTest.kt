package software.medusa.codefarm.backend.domain_logic

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import software.medusa.codefarm.backend.core.AiReviewRoundId
import software.medusa.codefarm.backend.core.AiReviewRunId
import software.medusa.codefarm.backend.core.AttemptTrigger
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.Feedback
import software.medusa.codefarm.backend.core.RepositoryId
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.TaskAttemptId
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.core.TaskRunId
import software.medusa.codefarm.backend.core.Verdict
import software.medusa.codefarm.backend.core.WorkJob
import software.medusa.codefarm.backend.storage.StoredAiReviewRound
import software.medusa.codefarm.backend.storage.StoredAttempt
import software.medusa.codefarm.backend.storage.StoredPullRequest
import software.medusa.codefarm.backend.storage.StoredRevision
import software.medusa.codefarm.backend.storage.StoredTask
import software.medusa.codefarm.backend.storage.StoredTaskRepository

class CycleAssemblyTest {
  private fun id(n: Long) = TaskId(UUID(0, n))

  @Test
  fun `finds loops through the graph`() {
    val graph = mapOf(id(1) to setOf(id(2)), id(2) to setOf(id(3)), id(3) to emptySet())
    assertFalse(closesLoop(graph, id(1)))
    assertTrue(closesLoop(graph + (id(3) to setOf(id(1))), id(1)))
  }

  @Test
  fun `titles tasks after their spec's first line`() {
    assertEquals("Fix it", titleOf("  ", "## Fix it\nsoon"))
    assertEquals("Given", titleOf("Given", "Spec"))
  }

  private fun task(n: Long, vararg dependsOn: Long, published: Boolean = false) =
      StoredTask(
          id = id(n),
          cycleId = CycleId(UUID(1, 1)),
          title = "Task $n",
          spec = "Do it",
          branch = "task-$n",
          createdAt = Instant.EPOCH,
          dependsOn = dependsOn.map(::id),
          repositories =
              listOf(
                  StoredTaskRepository(
                      RepositoryId(UUID(2, n)),
                      RepositoryName("owner/name"),
                      if (published) StoredPullRequest(1, "PR", "", null, Instant.EPOCH) else null,
                  )
              ),
      )

  private fun attempt(task: Long) =
      StoredAttempt(
          id = TaskAttemptId(UUID(3, task)),
          taskId = id(task),
          runId = TaskRunId(UUID(4, task)),
          trigger = AttemptTrigger.InitialAttempt,
          startedAt = Instant.EPOCH,
          revision = null,
      )

  @Test
  fun `a task is ready once it never had an attempt and its dependencies are published`() {
    val tasks = listOf(task(1, published = true), task(2, 1), task(3, 1, 2), task(4), task(5, 4))
    assertEquals(listOf(id(2), id(4)), readyTasks(tasks, listOf(attempt(1))))
    assertEquals(listOf(id(4)), readyTasks(tasks, listOf(attempt(1), attempt(2))))
  }

  @Test
  fun `marks an attempt whose job stopped retrying as stuck`() {
    val stuck = setOf<WorkJob>(WorkJob.AttemptJob(attempt(1).id))
    val dump =
        assertNotNull(
            assembleExecutionDump(TaskRecords(task(1), listOf(attempt(1)), emptyList(), stuck))
        )
    assertEquals(TaskAttemptInProgressState(stuck = true), dump.initialAttemptDump.state)
    assertNull(assembleExecutionDump(TaskRecords(task(2), emptyList(), emptyList(), stuck)))
  }

  private fun revision(number: Int) =
      StoredRevision(number, Instant.EPOCH, "Did it", ciPassed = true, emptyMap())

  @Test
  fun `follows the chain of attempts and AI rounds to the person's review`() {
    val roundOne = AiReviewRoundId(UUID(5, 1))
    val initial = attempt(1).copy(revision = revision(1))
    val followUp =
        initial.copy(
            id = TaskAttemptId(UUID(3, 9)),
            runId = TaskRunId(UUID(4, 9)),
            trigger = AttemptTrigger.AiReviewTrigger(roundOne),
            revision = null,
        )
    val rounds =
        listOf(
            StoredAiReviewRound(
                roundOne,
                initial.id,
                AiReviewRunId(UUID(6, 1)),
                Instant.EPOCH,
                Verdict.ChangesRequested(Feedback("Test it")),
            )
        )
    val reworking = TaskRecords(task(1), listOf(initial, followUp), rounds, emptySet())
    assertEquals(TaskStage.Work, stageOf(reworking, CycleState.Running))
    val requested =
        assertIs<ReviewRequestedChangesState>(
            assertNotNull(assembleExecutionDump(reworking)?.aiReviewDump).roundDumps.single().state
        )
    assertEquals("Test it", requested.changeRequestMessage)
    assertEquals(followUp.id, requested.followUpAttemptDump.id)

    val submitted = followUp.copy(revision = revision(2))
    val inReview =
        reworking.copy(
            attempts = listOf(initial, submitted),
            aiReviewRounds =
                rounds +
                    StoredAiReviewRound(
                        AiReviewRoundId(UUID(5, 2)),
                        submitted.id,
                        AiReviewRunId(UUID(6, 2)),
                        Instant.EPOCH,
                        null,
                    ),
        )
    assertEquals(TaskStage.AiReview, stageOf(inReview, CycleState.Stopped))

    val approved =
        inReview.copy(
            aiReviewRounds =
                inReview.aiReviewRounds.map { it.copy(verdict = it.verdict ?: Verdict.Approved) }
        )
    assertEquals(TaskStage.HumanReview, stageOf(approved, CycleState.Stopped))
    val dump = assertNotNull(assembleExecutionDump(approved))
    assertEquals(listOf(1, 2), dump.aiReviewDump?.roundDumps?.map { it.reviewedRevision.number })
    assertEquals(2, dump.humanReviewDump?.roundDumps?.single()?.reviewedRevision?.number)
  }
}
