package software.medusa.codefarm.backend.storage

import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import org.jooq.impl.DSL
import software.medusa.codefarm.backend.core.ApiKeyId
import software.medusa.codefarm.backend.core.PersonId
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.storage.jooq.Tables.API_KEYS

/** An API key, as stored: the key itself isn't, only its hash and first characters. */
data class StoredApiKey(
    val id: ApiKeyId,
    val name: String,
    val prefix: String,
    val createdAt: Instant,
    val lastUsedAt: Instant?,
)

/** The keys programs call the API with, each acting as the person who made it. */
class ApiKeyStore {
  /** The person's keys, oldest first. */
  fun listApiKeys(tx: ReadTransaction, owner: PersonId): List<StoredApiKey> =
      tx.dsl
          .selectFrom(API_KEYS)
          .where(API_KEYS.OWNER_ID.eq(owner.value))
          .orderBy(API_KEYS.CREATED_AT, API_KEYS.ID)
          .fetch {
            StoredApiKey(
                ApiKeyId(it.id),
                it.name,
                it.keyPrefix,
                it.createdAt.toInstant(),
                it.lastUsedAt?.toInstant(),
            )
          }

  fun insertApiKey(
      tx: Transaction,
      owner: PersonId,
      name: String,
      hash: ByteArray,
      prefix: String,
  ): ApiKeyId {
    val id = ApiKeyId(newUuid())
    tx.dsl
        .insertInto(API_KEYS)
        .set(API_KEYS.ID, id.value)
        .set(API_KEYS.OWNER_ID, owner.value)
        .set(API_KEYS.NAME, name)
        .set(API_KEYS.KEY_HASH, hash)
        .set(API_KEYS.KEY_PREFIX, prefix)
        .execute()
    return id
  }

  /** Deletes the person's key; false if they have no such key. */
  fun deleteApiKey(tx: Transaction, owner: PersonId, id: ApiKeyId): Boolean =
      tx.dsl
          .deleteFrom(API_KEYS)
          .where(API_KEYS.ID.eq(id.value), API_KEYS.OWNER_ID.eq(owner.value))
          .execute() > 0

  /**
   * The owner of the key with [hash], noting it was used, to the minute, so a busy key doesn't
   * write on every call; null if there's no such key.
   */
  fun useApiKey(tx: Transaction, hash: ByteArray): PersonId? {
    val key =
        tx.dsl
            .select(API_KEYS.ID, API_KEYS.OWNER_ID, API_KEYS.LAST_USED_AT)
            .from(API_KEYS)
            .where(API_KEYS.KEY_HASH.eq(hash))
            .fetchOne() ?: return null
    val now = OffsetDateTime.now()
    val lastUsed = key.value3()
    if (lastUsed == null || lastUsed.isBefore(now.minus(1, ChronoUnit.MINUTES))) {
      tx.dsl
          .update(API_KEYS)
          .set(API_KEYS.LAST_USED_AT, DSL.currentOffsetDateTime())
          .where(API_KEYS.ID.eq(key.value1()))
          .execute()
    }
    return PersonId(key.value2())
  }
}
