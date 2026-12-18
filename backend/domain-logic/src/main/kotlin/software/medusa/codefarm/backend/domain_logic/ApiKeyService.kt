package software.medusa.codefarm.backend.domain_logic

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import kotlinx.serialization.Serializable
import software.medusa.codefarm.backend.core.ApiKeyId
import software.medusa.codefarm.backend.core.PersonId
import software.medusa.codefarm.backend.storage.ApiKeyStore
import software.medusa.codefarm.backend.storage.Database

/** An API key, as its owner sees it: never the key itself, which is shown once, as it's made. */
@Serializable
data class ApiKeyDump(
    val id: ApiKeyId,
    val name: String,
    /** The key's first characters, to recognize it by. */
    val prefix: String,
    @Serializable(with = InstantSerializer::class) val createdAt: Instant,
    @Serializable(with = InstantSerializer::class) val lastUsedAt: Instant?,
)

sealed interface CreateApiKeyOutcome {
  /** The key itself, to show this once. */
  data class Created(val id: ApiKeyId, val key: String) : CreateApiKeyOutcome

  data object BlankName : CreateApiKeyOutcome
}

sealed interface RevokeApiKeyOutcome {
  data object Revoked : RevokeApiKeyOutcome

  data object NoSuchApiKey : RevokeApiKeyOutcome
}

/** What starts every key, so one is told from other secrets. */
private const val keyPrefix = "cf_"

/** How many random bytes a key has. */
private const val keyBytes = 32

/** How many of the key's characters are kept, to recognize it by. */
private const val shownLength = 10

/** The keys programs call the API with; only a key's hash is kept. */
class ApiKeyService(private val db: Database, private val keys: ApiKeyStore) {
  private val random = SecureRandom()

  fun dumpApiKeys(caller: PersonId): List<ApiKeyDump> = db.readSnapshot { tx ->
    keys.listApiKeys(tx, caller).map {
      ApiKeyDump(it.id, it.name, it.prefix, it.createdAt, it.lastUsedAt)
    }
  }

  fun createApiKey(caller: PersonId, name: String): CreateApiKeyOutcome {
    if (name.isBlank()) return CreateApiKeyOutcome.BlankName
    val key =
        keyPrefix +
            Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(ByteArray(keyBytes).also(random::nextBytes))
    val id = db.transaction { tx ->
      keys.insertApiKey(tx, caller, name.trim(), hashOf(key), key.take(shownLength))
    }
    return CreateApiKeyOutcome.Created(id, key)
  }

  fun revokeApiKey(caller: PersonId, id: ApiKeyId): RevokeApiKeyOutcome =
      if (db.transaction { tx -> keys.deleteApiKey(tx, caller, id) }) RevokeApiKeyOutcome.Revoked
      else RevokeApiKeyOutcome.NoSuchApiKey

  /** Who the key acts as; null if it isn't one, or was revoked. */
  fun personOfKey(key: String): PersonId? {
    if (!key.startsWith(keyPrefix)) return null
    return db.transaction { tx -> keys.useApiKey(tx, hashOf(key)) }
  }

  private fun hashOf(key: String): ByteArray =
      MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
}
