package software.medusa.codefarm.backend.storage

import java.time.Duration
import java.util.UUID
import javax.sql.DataSource

/**
 * A job the worker holds, under its [claim]: of [kind] `work`, where the agent works on its task,
 * `review`, where an AI reviews the work submitted, or `publish`, where the worker publishes it.
 */
data class ClaimedJob(
    val id: Long,
    val taskId: UUID,
    val kind: String,
    val claim: UUID,
    val attempts: Int,
)

/**
 * The jobs that run tasks, as the worker sees them: it claims one, renews its lease while running
 * it, and ends it or gives it back, only while it still holds it, so a worker that lost a job can't
 * write to it. [JobProgress] saves what it does meanwhile.
 */
class JobStore(
    private val dataSource: DataSource,
    private val messageRows: MessageRows = MessageRows(),
) {
  /**
   * Claims the oldest job that's queued, or whose worker stopped renewing its lease, for [lease].
   * Each claim counts as an attempt.
   */
  fun claim(lease: Duration): ClaimedJob? =
      dataSource.connection.use { connection ->
        val claim = UUID.randomUUID()
        connection
            .query(
                """
                UPDATE jobs SET state = 'running', claim = ?, attempts = attempts + 1,
                  lease_until = now() + ? * interval '1 millisecond', updated_at = now()
                WHERE id = (
                  SELECT id FROM jobs
                  WHERE state = 'queued' OR (state = 'running' AND lease_until < now())
                  ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                RETURNING id, task_id, kind, attempts
                """,
                claim,
                lease.toMillis(),
            ) {
              ClaimedJob(
                  it.getLong("id"),
                  it.getObject("task_id", UUID::class.java),
                  it.getString("kind"),
                  claim,
                  it.getInt("attempts"),
              )
            }
            .singleOrNull()
      }

  /** Extends the lease of a job the worker still holds; false once it doesn't. */
  fun renew(job: ClaimedJob, lease: Duration): Boolean =
      dataSource.connection.use { connection ->
        connection.update(
            """
            UPDATE jobs SET lease_until = now() + ? * interval '1 millisecond'
            WHERE id = ? AND claim = ? AND state = 'running'
            """,
            lease.toMillis(),
            job.id,
            job.claim,
        ) > 0
      }

  /**
   * Whether the job is over, e.g. as the person stopped it or deleted its task, rather than given
   * back or taken over by another worker, which carries on with it.
   */
  fun isOver(job: ClaimedJob): Boolean =
      dataSource.connection.use { connection ->
        connection
            .query("SELECT 1 FROM jobs WHERE id = ? AND state IN $activeStates", job.id) { true }
            .isEmpty()
      }

  /**
   * Ends a job the worker holds, as `done` or `failed`. A job that's done moves its task on, e.g.
   * from its agent's submitted work to its review.
   */
  fun finish(job: ClaimedJob, state: String, error: String? = null) {
    dataSource.transaction { connection ->
      val held =
          connection.update(
              """
              UPDATE jobs SET state = ?, error = ?, partial = NULL, step = NULL, lease_until = NULL,
                updated_at = now()
              WHERE id = ? AND claim = ? AND state = 'running'
              """,
              state,
              error,
              job.id,
              job.claim,
          ) > 0
      if (held && state == "done") onDone(connection, job.id, messageRows)
    }
  }

  /** Gives a job back to be taken again, as its worker stops, not counting the attempt. */
  fun release(job: ClaimedJob) {
    dataSource.connection.use { connection ->
      connection.update(
          """
          UPDATE jobs SET state = 'queued', claim = NULL, lease_until = NULL, partial = NULL, step = NULL,
            attempts = attempts - 1, updated_at = now()
          WHERE id = ? AND claim = ? AND state = 'running'
          """,
          job.id,
          job.claim,
      )
    }
  }
}
