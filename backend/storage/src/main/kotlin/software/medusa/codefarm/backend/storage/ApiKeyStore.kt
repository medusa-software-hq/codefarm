package software.medusa.codefarm.backend.storage

import io.micronaut.serde.annotation.Serdeable
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.sql.DataSource

/** An API key as its owner's list shows it: never the key itself, which isn't kept. */
@Serdeable
data class ApiKeyView(
    val id: UUID,
    val name: String,
    /** The key's first characters, which the person recognizes it by. */
    val prefix: String,
    val createdAt: Instant,
    /** When it was last used, to the minute, if it was. */
    val lastUsedAt: Instant?,
)

/** A key just made: [key] is the key itself, which is shown this once. */
@Serdeable data class NewApiKey(val id: UUID, val key: String, val view: ApiKeyView)

/** Whom a key acts as: the IAP subject and email of the person who made it. */
data class ApiKeyOwner(val subject: String, val email: String)

/** What came of making a key. */
sealed interface ApiKeyResult {
  data class Made(val key: NewApiKey) : ApiKeyResult

  /** It can't be made, as [reason] says. */
  data class Refused(val reason: String) : ApiKeyResult
}

/** What every key starts with, so it's recognized as Codefarm's, e.g. by secret scanners. */
const val apiKeyPrefix = "cf_"

/** The random bytes of a key: 256 bits, so a hash of it needs no salt or slowness. */
private const val keyBytes = 32

/** How many of a key's characters, after [apiKeyPrefix], its owner's list shows. */
private const val shownCharacters = 6

/** How many keys a person may have at a time. */
const val maxApiKeys = 20

private val random = SecureRandom()

private fun hashOf(key: String): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.US_ASCII))

/**
 * People's API keys, each acting as the person who made it. Only a key's hash is kept, so a key is
 * shown once, as it's made; a lost one is revoked and replaced.
 */
class ApiKeyStore(private val dataSource: DataSource) {
  /** [owner]'s keys, oldest first. */
  fun list(owner: String): List<ApiKeyView> = dataSource.transaction { connection ->
    connection.query(
        """
        SELECT id, name, prefix, created_at, last_used_at FROM api_keys
        WHERE owner = ? ORDER BY created_at, id
        """,
        owner,
    ) {
      ApiKeyView(
          id = it.getObject("id", UUID::class.java),
          name = it.getString("name"),
          prefix = it.getString("prefix"),
          createdAt = it.getTimestamp("created_at").toInstant(),
          lastUsedAt = it.getTimestamp("last_used_at")?.toInstant(),
      )
    }
  }

  /** Makes a key called [name] that acts as [owner], unless they have [maxApiKeys] already. */
  fun create(owner: ApiKeyOwner, name: String): ApiKeyResult =
      dataSource.transaction { connection ->
        // One person's keys are made one at a time, so two at once can't both pass the limit
        connection.query(
            "SELECT pg_advisory_xact_lock(hashtext(?))",
            "api-keys:${owner.subject}",
        ) {}
        val count =
            connection
                .query("SELECT count(*) FROM api_keys WHERE owner = ?", owner.subject) {
                  it.getInt(1)
                }
                .single()
        if (count >= maxApiKeys) {
          return@transaction ApiKeyResult.Refused(
              "You have $maxApiKeys keys already. Revoke one first."
          )
        }

        val bytes = ByteArray(keyBytes).also(random::nextBytes)
        val key = apiKeyPrefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val prefix = key.take(apiKeyPrefix.length + shownCharacters)
        val id = UUID.randomUUID()
        val createdAt =
            connection
                .query(
                    """
                INSERT INTO api_keys (id, owner, owner_email, name, hash, prefix)
                VALUES (?, ?, ?, ?, ?, ?) RETURNING created_at
                """,
                    id,
                    owner.subject,
                    owner.email,
                    name,
                    hashOf(key),
                    prefix,
                ) {
                  it.getTimestamp(1).toInstant()
                }
                .single()

        ApiKeyResult.Made(NewApiKey(id, key, ApiKeyView(id, name, prefix, createdAt, null)))
      }

  /** Revokes [owner]'s key [id], giving whether there was one. */
  fun revoke(owner: String, id: UUID): Boolean = dataSource.transaction { connection ->
    connection.update("DELETE FROM api_keys WHERE id = ? AND owner = ?", id, owner) > 0
  }

  /**
   * Whom [key] acts as, if it's a key that wasn't revoked, noting that it was used: to the minute,
   * so a busy key writes once a minute, not on every request.
   */
  fun ownerOf(key: String): ApiKeyOwner? {
    if (!key.startsWith(apiKeyPrefix)) return null
    return dataSource.transaction { connection ->
      val (id, owner) =
          connection
              .query("SELECT id, owner, owner_email FROM api_keys WHERE hash = ?", hashOf(key)) {
                val owner = ApiKeyOwner(it.getString("owner"), it.getString("owner_email"))
                it.getObject("id", UUID::class.java) to owner
              }
              .singleOrNull() ?: return@transaction null
      connection.update(
          """
          UPDATE api_keys SET last_used_at = date_trunc('minute', now())
          WHERE id = ? AND last_used_at IS DISTINCT FROM date_trunc('minute', now())
          """,
          id,
      )
      owner
    }
  }
}
