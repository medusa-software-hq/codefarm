package software.medusa.codefarm.backend.storage

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import javax.sql.DataSource
import org.flywaydb.core.Flyway
import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.exception.DataAccessException
import org.jooq.impl.DSL
import org.slf4j.LoggerFactory

/**
 * A transaction that only reads. Services get one from [Database] and pass it to stores; only this
 * module can see inside it.
 */
open class ReadTransaction internal constructor(internal val dsl: DSLContext)

/** A transaction that may write, and run actions once it has committed. */
class Transaction internal constructor(dsl: DSLContext) : ReadTransaction(dsl) {
  private val actions = mutableListOf<() -> Unit>()

  /** Runs [action] after the commit, e.g. to announce a change; never if the transaction fails. */
  fun afterCommit(action: () -> Unit) {
    actions += action
  }

  internal fun runAfterCommit() {
    for (action in actions) {
      runCatching(action).onFailure { logger.error("An after-commit action failed", it) }
    }
  }

  private companion object {
    val logger = LoggerFactory.getLogger(Transaction::class.java)
  }
}

/** The PostgreSQL that holds the domain records. Only services open its transactions. */
class Database(dataSource: DataSource) {
  private val dsl = DSL.using(dataSource, SQLDialect.POSTGRES)

  /**
   * Runs [block] in a transaction and commits it, then runs its after-commit actions. A deadlock or
   * serialization failure retries the whole block, so it must not have effects outside the
   * transaction, which the block not being `suspend` mostly ensures.
   */
  fun <T> transaction(block: (Transaction) -> T): T {
    var attempt = 1
    while (true) {
      lateinit var tx: Transaction
      val result =
          try {
            dsl.transactionResult { config ->
              tx = Transaction(config.dsl())
              block(tx)
            }
          } catch (e: DataAccessException) {
            if (attempt < maxTries && e.sqlState() in retriedStates) {
              attempt++
              continue
            }
            throw e
          }
      tx.runAfterCommit()
      return result
    }
  }

  /** Runs [block] in a read-only transaction that sees one moment, whatever it reads. */
  fun <T> readSnapshot(block: (ReadTransaction) -> T): T = dsl.transactionResult { config ->
    config.dsl().execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
    block(ReadTransaction(config.dsl()))
  }

  companion object {
    private const val maxTries = 3
    private const val idleTimeoutMillis = 60_000L
    private const val poolSize = 10

    /** Deadlock detected, and serialization failure. */
    private val retriedStates = setOf("40P01", "40001")

    /** A pool of connections to [url], as [user] with [password]. */
    fun connect(url: String, user: String?, password: String?): HikariDataSource =
        HikariDataSource(
            HikariConfig().apply {
              jdbcUrl = url
              username = user
              this.password = password
              // Neon suspends after five minutes without a query; idle connections don't count,
              // but they would be cut, so none are kept open for long
              minimumIdle = 0
              idleTimeout = idleTimeoutMillis
              maximumPoolSize = poolSize
            }
        )

    /** Brings the schema of [dataSource] up to date; a step of its own, before a version starts. */
    fun migrate(dataSource: DataSource) {
      Flyway.configure().dataSource(dataSource).load().migrate()
    }
  }
}
