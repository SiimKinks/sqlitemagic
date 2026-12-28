package com.siimkinks.sqlitemagic

import androidx.annotation.CheckResult
import com.siimkinks.sqlitemagic.internal.InternalSqliteMagicApi
import com.siimkinks.sqlitemagic.internal.sql.ExpressionNode
import com.siimkinks.sqlitemagic.internal.sql.compileMutation

/**
 * Raw SQL statement that changes rows, such as INSERT, UPDATE or DELETE.
 *
 * Statements are immutable and can be reused.
 */
class RawMutationQuery internal constructor(
  private val raw: ExpressionNode.Raw,
  private val notifiedTables: Array<String> = emptyArray(),
  private val throughView: Boolean = false,
  private val connection: DbConnectionImpl? = null
) : TriggerStatement {
  /**
   * Define tables that this statement changes.
   *
   * Observed queries of these tables are re-run after the statement changes any rows, together with queries of the
   * tables that foreign key actions and registered triggers reach from them. Calling this method again replaces the
   * previously defined tables.
   *
   * @param table Table that this statement changes
   * @param tables Additional tables that this statement changes
   * @return Raw SQL statement with the defined tables
   */
  @CheckResult
  fun notifies(table: Table<*>, vararg tables: Table<*>) = RawMutationQuery(
    raw = raw,
    notifiedTables = Array(tables.size + 1) { index ->
      when (index) {
        0 -> table.name
        else -> tables[index - 1].name
      }
    },
    throughView = table.isView || tables.any(Table<*>::isView),
    connection = connection
  )

  /**
   * Configure this statement to use provided connection for database operation.
   *
   * @param connection Database connection
   * @return Raw SQL statement
   */
  @CheckResult
  fun usingConnection(connection: DbConnection) = RawMutationQuery(
    raw = raw,
    notifiedTables = notifiedTables,
    throughView = throughView,
    connection = connection as DbConnectionImpl
  )

  /**
   * Compile this SQL statement.
   *
   * Result object is immutable and can be shared between threads without any side effects.
   *
   * @return Immutable compiled statement
   */
  @CheckResult
  fun compile() = compileMutation(
    renderable = raw,
    connection = connection,
    tables = notifiedTables,
    effect = TableEffect.KEY_REPLACE,
    throughView = throughView
  )

  /**
   * Compile and execute this statement against a database.
   *
   * This method runs synchronously in the calling thread.
   *
   * @return Number of inserted, updated or deleted rows
   */
  fun execute(): Int = compile().execute()

  @InternalSqliteMagicApi
  override val triggerStep
    get() = TriggerStep(
      statement = raw,
      changes = TableChanges(
        tables = notifiedTables,
        effect = TableEffect.KEY_REPLACE
      )
    )
}
