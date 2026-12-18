package software.medusa.codefarm.backend.domain_logic

import software.medusa.codefarm.backend.core.CycleState
import software.medusa.codefarm.backend.core.PersonId
import software.medusa.codefarm.backend.storage.CycleStore
import software.medusa.codefarm.backend.storage.Database
import software.medusa.codefarm.backend.storage.PersonStore

/** Tells people apart; the API layer asks it who signed in. */
class PersonService(
    private val db: Database,
    private val persons: PersonStore,
    private val cycles: CycleStore,
) {
  /**
   * The person who signs in with [email]. Someone new gets a current cycle to plan in, so there's
   * always one.
   */
  fun personOf(email: String): PersonId {
    db.readSnapshot { tx -> persons.findPerson(tx, email) }
        ?.let {
          return it.id
        }
    return db.transaction { tx ->
      val person = persons.insertPerson(tx, email)
      if (person == null) {
        // Someone else added them in the meantime
        checkNotNull(persons.findPerson(tx, email)).id
      } else {
        cycles.insertCycle(tx, person.id, position = 1, state = CycleState.Stopped)
        person.id
      }
    }
  }
}
