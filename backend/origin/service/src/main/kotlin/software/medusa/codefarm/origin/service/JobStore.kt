package software.medusa.codefarm.origin.service

import jakarta.inject.Singleton
import java.time.Duration
import java.util.UUID
import javax.sql.DataSource

/** A job the worker holds, under its [claim]. */
data class ClaimedJob(val id: Long, val conversationId: UUID, val claim: UUID, val attempts: Int)

/**
 * The jobs as the worker sees them: it claims one, renews its lease while running it, and saves the
 * agent's steps only while it still holds it, so a worker that lost a job can't write to it.
 */
@Singleton
class JobStore(private val dataSource: DataSource, private val messageRows: MessageRows) {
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
                RETURNING id, conversation_id, attempts
                """,
                claim,
                lease.toMillis(),
            ) {
              ClaimedJob(
                  it.getLong("id"),
                  it.getObject("conversation_id", UUID::class.java),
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

  fun messages(job: ClaimedJob): List<ChatMessage> =
      dataSource.connection.use { messageRows.of(it, job.conversationId) }

  /** Saves what the agent said or a tool answered, if the worker still holds the job. */
  fun append(job: ClaimedJob, message: ChatMessage, lease: Duration): Boolean =
      dataSource.transaction { connection ->
        val held =
            connection.update(
                """
                UPDATE jobs SET partial = NULL, lease_until = now() + ? * interval '1 millisecond',
                  updated_at = now()
                WHERE id = ? AND claim = ? AND state = 'running'
                """,
                lease.toMillis(),
                job.id,
                job.claim,
            ) > 0
        if (held) messageRows.insert(connection, job.conversationId, message)
        held
      }

  /** Saves the answer as it's being written, if the worker still holds the job. */
  fun setPartial(job: ClaimedJob, partial: String, lease: Duration): Boolean =
      dataSource.connection.use { connection ->
        connection.update(
            """
            UPDATE jobs SET partial = ?, lease_until = now() + ? * interval '1 millisecond',
              updated_at = now()
            WHERE id = ? AND claim = ? AND state = 'running'
            """,
            partial,
            lease.toMillis(),
            job.id,
            job.claim,
        ) > 0
      }

  /** Ends a job the worker holds, as `done` or `failed`. */
  fun finish(job: ClaimedJob, state: String, error: String? = null) {
    dataSource.connection.use { connection ->
      connection.update(
          """
          UPDATE jobs SET state = ?, error = ?, partial = NULL, lease_until = NULL,
            updated_at = now()
          WHERE id = ? AND claim = ? AND state = 'running'
          """,
          state,
          error,
          job.id,
          job.claim,
      )
    }
  }

  /** Gives a job back to be taken again, as its worker stops, not counting the attempt. */
  fun release(job: ClaimedJob) {
    dataSource.connection.use { connection ->
      connection.update(
          """
          UPDATE jobs SET state = 'queued', claim = NULL, lease_until = NULL, partial = NULL,
            attempts = attempts - 1, updated_at = now()
          WHERE id = ? AND claim = ? AND state = 'running'
          """,
          job.id,
          job.claim,
      )
    }
  }
}
