package software.medusa.codefarm.backend.storage

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import javax.sql.DataSource

/** Runs [block] in a transaction, committed if it returns and rolled back if it throws. */
fun <T> DataSource.transaction(block: (Connection) -> T): T = connection.use { connection ->
  connection.autoCommit = false
  transact(connection, block)
}

/**
 * Runs [block] on one snapshot of the database, so what it reads in several queries agrees, e.g. a
 * task's stage with its jobs while the worker moves it on.
 */
fun <T> DataSource.snapshot(block: (Connection) -> T): T = connection.use { connection ->
  connection.autoCommit = false
  // The pool sets it back as the connection returns
  connection.transactionIsolation = Connection.TRANSACTION_REPEATABLE_READ
  connection.isReadOnly = true
  transact(connection, block)
}

private fun <T> transact(connection: Connection, block: (Connection) -> T): T {
  var committed = false
  return try {
    block(connection).also {
      connection.commit()
      committed = true
    }
  } finally {
    if (!committed) connection.rollback()
  }
}

/** Runs a statement, with [parameters] in place of its `?`s, giving how many rows it changed. */
fun Connection.update(sql: String, vararg parameters: Any?): Int =
    prepare(sql, parameters).use { it.executeUpdate() }

/** Runs a query, with [parameters] in place of its `?`s, reading each row it gives with [row]. */
fun <T> Connection.query(sql: String, vararg parameters: Any?, row: (ResultSet) -> T): List<T> =
    prepare(sql, parameters).use { statement ->
      statement.executeQuery().use { rows -> buildList { while (rows.next()) add(row(rows)) } }
    }

private fun Connection.prepare(sql: String, parameters: Array<out Any?>): PreparedStatement =
    prepareStatement(sql).apply {
      parameters.forEachIndexed { index, value ->
        // A null is untyped; text suits every column a null goes to
        if (value == null) setNull(index + 1, Types.VARCHAR) else setObject(index + 1, value)
      }
    }
