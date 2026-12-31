package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.internal.LogUtil.loggingStatement
import com.siimkinks.sqlitemagic.internal.MutationResults
import com.siimkinks.sqlitemagic.internal.sql.NativeValue
import com.siimkinks.sqlitemagic.internal.sql.PreparedQuery
import com.siimkinks.sqlitemagic.internal.sql.bindNativeValues

/**
 * Compiled SQL statement that changes rows: INSERT, UPDATE or DELETE.
 */
class CompiledMutation internal constructor(
  private val prepared: PreparedQuery,
  internal val arguments: List<NativeValue>,
  private val tables: Array<out String>,
  private val effect: TableEffect,
  private val assignedColumns: AssignedColumns?,
  private val throughView: Boolean,
  private val cache: Boolean,
  private val skipped: Boolean,
  private val prelude: List<String>
) {
  /**
   * SQL of this statement.
   */
  val sql get() = prepared.sql

  /**
   * Execute this compiled statement against a database.
   *
   * This method runs synchronously in the calling thread.
   *
   * @return Number of inserted, updated or deleted rows
   */
  fun execute(): Int = when {
    skipped -> 0
    prelude.isNotEmpty() -> resolveConnection().atomically(
      operation = ::executeUpdateDelete,
      keep = { true }
    )
    else -> executeUpdateDelete()
  }

  private fun executeUpdateDelete() = execute(
    run = MutationResults::executeUpdateDelete,
    changed = { prelude.isNotEmpty() || it > 0 }
  )

  internal fun executeRowId() = execute(
    run = MutationResults::executeInsert,
    changed = { it != null }
  )

  private inline fun <T> execute(
    run: (MutationResults, SQLiteStatement) -> T,
    changed: (T) -> Boolean
  ): T {
    val connection = resolveConnection()
    val tracksChanges = throughView || connection.mayChangeUnreported(
      tables = tables,
      effect = effect
    )
    var changedUnreported = false
    val result = connection.write { pooled ->
      prelude.forEach(pooled::execute)
      loggingMutation(prepared.sql) {
        pooled.withStatement(
          sql = prepared.sql,
          cache = cache
        ) { statement ->
          bindNativeValues(
            statement = statement,
            values = arguments
          )
          notifyingOnFailure(
            notify = { connection.sendChangedTables() },
            block = {
              pooled.trackingChanges(
                tracked = tracksChanges,
                reported = changed,
                onUnreported = { changedUnreported = true },
                block = { run(pooled.mutations, statement) }
              )
            }
          )
        }
      }
    }
    if (changedUnreported || changed(result)) {
      connection.sendChangedTables()
    }
    return result
  }

  private fun DbConnectionImpl.sendChangedTables() = sendTableTriggers(
    tables = tables,
    effect = effect,
    assignedColumns = assignedColumns
  )

  internal fun resolveConnection() = prepared.connection.orDefault()
}

internal inline fun <T> loggingMutation(sql: String, block: () -> T) = loggingStatement(
  label = "STATEMENT",
  sql = sql,
  rowCount = { result ->
    when (result) {
      null -> 0
      is Int -> result
      else -> 1
    }
  },
  block = block
)

internal inline fun <T> notifyingOnFailure(notify: () -> Unit, block: () -> T) = try {
  block()
} catch (failure: Throwable) {
  try {
    notify()
  } catch (triggerFailure: Throwable) {
    failure.addSuppressed(triggerFailure)
  }
  throw failure
}
