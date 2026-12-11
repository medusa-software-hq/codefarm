package software.medusa.codefarm.backend.storage

import io.micronaut.serde.annotation.Serdeable
import java.sql.Connection
import javax.sql.DataSource

/**
 * A repository Codefarm's tasks may work on, as `owner/name` on GitHub, and whether a task that
 * wasn't published works on it, in a cycle that isn't past, so it can't be taken off the list.
 */
@Serdeable data class Repository(val name: String, val inUse: Boolean)

/**
 * A query of the tasks that weren't published and work on the repository [name], an SQL expression,
 * in cycles that aren't past.
 */
private fun usersOf(name: String) =
    """
    SELECT t.title, t.created_at FROM tasks t
    JOIN task_repositories r ON r.task_id = t.id
    JOIN cycles c ON c.id = t.cycle_id
    WHERE lower(r.repository) = lower($name) AND t.stage <> 'published' AND c.state <> 'past'
    """

/** What came of changing the list of repositories. */
sealed interface RepositoryResult {
  data object Done : RepositoryResult

  data object NotFound : RepositoryResult

  /** It can't be done, as [reason] says. */
  data class Refused(val reason: String) : RepositoryResult
}

/**
 * The repositories Codefarm's tasks may work on: one list for everyone, as Codefarm's one GitHub
 * token reaches them. Each task picks the ones it works on from it.
 */
class RepositoryStore(private val dataSource: DataSource) {
  /** The repositories, by name. */
  fun list(): List<Repository> = dataSource.transaction { connection ->
    connection.query(
        """
        SELECT l.name, EXISTS (${usersOf("l.name")}) AS in_use
        FROM repositories l ORDER BY lower(l.name)
        """
    ) {
      Repository(it.getString("name"), it.getBoolean("in_use"))
    }
  }

  /** Lists the repository [name], as `owner/name`, unless it's there. */
  fun add(name: String): RepositoryResult = dataSource.transaction { connection ->
    val added =
        connection.update(
            "INSERT INTO repositories (name) VALUES (?) ON CONFLICT DO NOTHING",
            name,
        )
    if (added == 0) RepositoryResult.Refused("`$name` is listed already") else RepositoryResult.Done
  }

  /**
   * Takes the repository [name] off the list, unless a task that wasn't published works on it, in a
   * cycle that isn't past: a published task, or one left unfinished in a past cycle, keeps the
   * repository it worked on, with its pull request.
   */
  fun remove(name: String): RepositoryResult = dataSource.transaction { connection ->
    val listed =
        connection
            .query("SELECT name FROM repositories WHERE lower(name) = lower(?) FOR UPDATE", name) {
              it.getString(1)
            }
            .singleOrNull() ?: return@transaction RepositoryResult.NotFound
    val users =
        connection.query(
            "SELECT DISTINCT * FROM (${usersOf("?")}) u ORDER BY u.created_at",
            listed,
        ) {
          it.getString(1)
        }
    if (users.isNotEmpty()) {
      return@transaction RepositoryResult.Refused(
          "Tasks that weren't published work on `$listed`: " +
              users.joinToString { "“$it”" } +
              ". Take it off them first."
      )
    }
    connection.update("DELETE FROM repositories WHERE name = ?", listed)
    RepositoryResult.Done
  }
}

/**
 * The repositories listed, as each is listed, for [names], in their order, once each; or the first
 * of [names] that isn't listed.
 */
internal fun listedRepositories(
    connection: Connection,
    names: List<String>,
): Result<List<String>> {
  val listed = mutableListOf<String>()
  for (name in names) {
    val repository =
        connection
            .query("SELECT name FROM repositories WHERE lower(name) = lower(?) FOR SHARE", name) {
              it.getString(1)
            }
            .singleOrNull()
            ?: return Result.failure(IllegalArgumentException("`$name` isn't a listed repository"))
    if (repository !in listed) listed += repository
  }
  return Result.success(listed)
}
