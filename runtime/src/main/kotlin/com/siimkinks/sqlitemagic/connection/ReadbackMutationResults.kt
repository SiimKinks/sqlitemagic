package com.siimkinks.sqlitemagic.connection

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.internal.MutationResults

internal class ReadbackMutationResults(connection: SQLiteConnection) : MutationResults {
  private val results = RetainedQuery(
    connection = connection,
    sql = "SELECT changes(), last_insert_rowid()"
  )
  private val totalChanges = RetainedQuery(
    connection = connection,
    sql = "SELECT total_changes()"
  )

  override fun executeInsert(statement: SQLiteStatement): Long? {
    statement.stepToEnd()
    return results.read { row ->
      when (row.getLong(0)) {
        0L -> null
        else -> row.getLong(1)
      }
    }
  }

  override fun executeUpdateDelete(statement: SQLiteStatement): Int {
    statement.stepToEnd()
    return results.read { it.getLong(0).toInt() }
  }

  override fun totalChanges() = totalChanges.read { it.getLong(0) }

  fun close() {
    results.close()
    totalChanges.close()
  }
}

private class RetainedQuery(
  private val connection: SQLiteConnection,
  private val sql: String
) {
  private var statement: SQLiteStatement? = null

  inline fun <T> read(value: (SQLiteStatement) -> T): T {
    val row = statement ?: connection
      .prepare(sql)
      .also { statement = it }
    return try {
      row.step()
      value(row)
    } finally {
      row.reset()
    }
  }

  fun close() {
    statement?.close(quietly = true)
    statement = null
  }
}

private fun SQLiteStatement.stepToEnd() {
  while (step()) continue
}

internal class PinnedMutationResults(
  private val pooled: PooledConnection,
  private val results: MutationResults
) : MutationResults {
  override fun executeInsert(statement: SQLiteStatement) = pooled.pinned { results.executeInsert(statement) }

  override fun executeUpdateDelete(statement: SQLiteStatement) = pooled.pinned {
    results.executeUpdateDelete(statement)
  }

  override fun totalChanges() = results.totalChanges()
}
