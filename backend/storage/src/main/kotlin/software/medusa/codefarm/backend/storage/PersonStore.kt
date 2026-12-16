package software.medusa.codefarm.backend.storage

import software.medusa.codefarm.backend.core.PersonId
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.storage.jooq.Tables.PERSONS

/** A person, as stored. */
data class StoredPerson(val id: PersonId, val email: String)

/** People, by the email they sign in with. */
class PersonStore {
  fun findPerson(tx: ReadTransaction, email: String): StoredPerson? =
      tx.dsl.selectFrom(PERSONS).where(PERSONS.EMAIL.eq(email)).fetchOne {
        StoredPerson(PersonId(it.id), it.email)
      }

  /** Adds a person with [email], unless there is one; null if there was. */
  fun insertPerson(tx: Transaction, email: String): StoredPerson? {
    val id = PersonId(newUuid())
    val inserted =
        tx.dsl
            .insertInto(PERSONS)
            .set(PERSONS.ID, id.value)
            .set(PERSONS.EMAIL, email)
            .onConflictDoNothing()
            .execute()
    return if (inserted == 0) null else StoredPerson(id, email)
  }
}
