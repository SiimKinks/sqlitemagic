@file:OptIn(ExperimentalTypeInference::class)
@file:Suppress("FunctionName", "PropertyName")

package com.siimkinks.sqlitemagic

import androidx.annotation.CheckResult
import com.siimkinks.sqlitemagic.internal.InternalSqliteMagicApi
import com.siimkinks.sqlitemagic.internal.SqlUtil.quoteSqlIdentifier
import com.siimkinks.sqlitemagic.internal.SqliteSchema
import com.siimkinks.sqlitemagic.internal.appendQuotedSqlIdentifier
import com.siimkinks.sqlitemagic.internal.sql.NativeValue
import com.siimkinks.sqlitemagic.internal.sql.SqlRenderable
import com.siimkinks.sqlitemagic.internal.sql.SqlRenderingContext
import com.siimkinks.sqlitemagic.internal.sql.TriggerFacts
import kotlin.experimental.ExperimentalTypeInference
import kotlin.jvm.JvmName

/**
 * Create a new builder for an SQL trigger: statements that SQLite runs for each row that is inserted, updated or
 * deleted.
 *
 * Register triggers with `triggers` of the database connection builder. The database then stores exactly the
 * registered triggers: they are created, changed and removed when the database opens, without a migration. Observed
 * queries of the tables that a trigger changes are re-run.
 *
 * Example:
 * ```
 * val LOG_TITLE = TRIGGER("log_title") AFTER UPDATE OF BOOK.TITLE ON BOOK WHEN {
 *   NEW.TITLE IS_DISTINCT_FROM OLD.TITLE
 * } BEGIN {
 *   INSERT INTO TITLE_LOG COLUMNS TITLE_LOG.TITLE VALUES OLD.TITLE
 * }
 *
 * SqliteMagic.builder(application)
 *     .triggers(LOG_TITLE)
 * ```
 *
 * @param name Name of the trigger, unique in the database
 * @return SQL trigger builder
 * @see [SQLite documentation: CREATE TRIGGER](https://www.sqlite.org/lang_createtrigger.html)
 */
@CheckResult
fun TRIGGER(name: String) = TriggerTimeStage(name)

/**
 * SQL trigger that a database connection can register.
 *
 * Start triggers with [TRIGGER].
 */
class TriggerDefinition internal constructor(
  private val header: TriggerHeader,
  private val condition: (() -> SqlExpression<Boolean, *, *>)?,
  private val body: () -> List<TriggerStatement>
) {
  internal fun compile() = namingTrigger(header.name) {
    val steps = body().map(TriggerStatement::triggerStep)
    CompiledTrigger(
      name = header.name,
      sql = render(steps),
      schema = header.table.objectIdentity.schema,
      table = header.table.name,
      event = header.event,
      runsBeforeChange = header.time != TriggerTime.AFTER,
      changes = steps.mapNotNull(TriggerStep::changes)
    )
  }

  private fun render(steps: List<TriggerStep>) = buildString {
    val facts = TriggerFacts(
      triggerName = header.name,
      rows = header.rows
    )
    append(triggerSqlPrefix(header.name))
    append(' ')
    append(header.time.sql)
    append(' ')
    append(header.event)
    if (header.columns.isNotEmpty()) {
      header.columns.joinTo(
        buffer = this,
        prefix = " OF ",
        transform = { it.quotedName }
      )
    }
    append(" ON ")
    appendQuotedSqlIdentifier(header.table.name)
    condition?.let { condition ->
      append(" WHEN ")
      append(facts.rendered(condition().node))
    }
    append(" BEGIN ")
    steps.forEach { step ->
      append(facts.rendered(step.statement))
      append("; ")
    }
    append("END")
  }

  private fun TriggerFacts.rendered(renderable: SqlRenderable) = SqlRenderingContext(this)
    .also(renderable::render)
    .sql

  override fun toString() = "TRIGGER(${header.name})"
}

internal enum class TriggerTime(val sql: String) {
  AFTER("AFTER"),
  BEFORE("BEFORE"),
  INSTEAD_OF("INSTEAD OF")
}

internal enum class TriggerEvent {
  INSERT,
  UPDATE,
  DELETE
}

internal class TriggerHeader(
  val name: String,
  val time: TriggerTime,
  val event: TriggerEvent,
  val columns: List<Column<*, *, *, *, *, *, *>>,
  val table: Table<*>,
  val rows: List<Table<*>>
)

internal class CompiledTrigger(
  val name: String,
  val sql: String,
  val schema: SqliteSchema,
  val table: String,
  val event: TriggerEvent,
  val runsBeforeChange: Boolean,
  val changes: List<TableChanges>
)

internal fun triggerSqlPrefix(name: String) = "$CREATE_TRIGGER${quoteSqlIdentifier(name)} /* sqlitemagic */"

internal inline fun <T> namingTrigger(name: String, block: () -> T) = try {
  block()
} catch (exception: Exception) {
  throw IllegalStateException("Error creating trigger $name", exception)
}

internal const val CREATE_TRIGGER = "CREATE TRIGGER "

/**
 * SQL statement in the body of a trigger: INSERT, UPDATE, DELETE, a raw one or `RAISE`.
 */
sealed interface TriggerStatement {
  @InternalSqliteMagicApi
  val triggerStep: TriggerStep
}

@InternalSqliteMagicApi
class TriggerStep internal constructor(
  internal val statement: SqlRenderable,
  internal val changes: TableChanges? = null
)

private class RaiseStatement(
  private val function: String,
  private val message: String? = null
) : TriggerStatement, SqlRenderable {
  override val triggerStep get() = TriggerStep(this)

  override fun render(context: SqlRenderingContext) {
    context.sql
      .append("SELECT RAISE(")
      .append(function)
    if (message != null) {
      context.sql.append(", ")
      context.appendLiteral(NativeValue.Text(message))
    }
    context.sql.append(')')
  }
}

/**
 * Builder for SQL trigger.
 *
 * Start triggers with [TRIGGER].
 */
class TriggerTimeStage internal constructor(private val name: String) {
  /**
   * Run the trigger after a row is inserted.
   *
   * @param event [INSERT]
   * @return SQL trigger builder
   */
  @CheckResult
  infix fun AFTER(event: Insert) = InsertTriggerStage(
    name = name,
    time = TriggerTime.AFTER
  )

  /**
   * Run the trigger after a row is updated.
   *
   * @param event [UPDATE]
   * @return SQL trigger builder
   */
  @CheckResult
  infix fun AFTER(event: Update) = UpdateTriggerStage(
    name = name,
    time = TriggerTime.AFTER
  )

  /**
   * Run the trigger after a row is deleted.
   *
   * @param event [DELETE]
   * @return SQL trigger builder
   */
  @CheckResult
  infix fun AFTER(event: Delete) = DeleteTriggerStage(
    name = name,
    time = TriggerTime.AFTER
  )

  /**
   * Run the trigger before a row is inserted.
   *
   * `NEW` has no generated ID yet, and a trigger that itself changes the row being inserted has undefined results.
   *
   * @param event [INSERT]
   * @return SQL trigger builder
   */
  @CheckResult
  infix fun BEFORE(event: Insert) = InsertTriggerStage(
    name = name,
    time = TriggerTime.BEFORE
  )

  /**
   * Run the trigger before a row is updated.
   *
   * A trigger that itself changes or deletes the row being updated has undefined results, and can damage a
   * full-text index of the table. Use [AFTER] for that.
   *
   * @param event [UPDATE]
   * @return SQL trigger builder
   */
  @CheckResult
  infix fun BEFORE(event: Update) = UpdateTriggerStage(
    name = name,
    time = TriggerTime.BEFORE
  )

  /**
   * Run the trigger before a row is deleted.
   *
   * A trigger that itself changes or deletes the row being deleted has undefined results, and can damage a
   * full-text index of the table. Use [AFTER] for that.
   *
   * @param event [DELETE]
   * @return SQL trigger builder
   */
  @CheckResult
  infix fun BEFORE(event: Delete) = DeleteTriggerStage(
    name = name,
    time = TriggerTime.BEFORE
  )

  /**
   * Run the trigger instead of inserting a row into a view.
   *
   * SQLite reports 0 inserted rows for such a statement.
   *
   * @param event [INSERT]
   * @return SQL trigger builder
   */
  @CheckResult
  infix fun INSTEAD_OF(event: Insert) = InsertTriggerStage(
    name = name,
    time = TriggerTime.INSTEAD_OF
  )

  /**
   * Run the trigger instead of updating a row of a view.
   *
   * SQLite reports 0 updated rows for such a statement.
   *
   * @param event [UPDATE]
   * @return SQL trigger builder
   */
  @CheckResult
  infix fun INSTEAD_OF(event: Update) = UpdateTriggerStage(
    name = name,
    time = TriggerTime.INSTEAD_OF
  )

  /**
   * Run the trigger instead of deleting a row of a view.
   *
   * SQLite reports 0 deleted rows for such a statement.
   *
   * @param event [DELETE]
   * @return SQL trigger builder
   */
  @CheckResult
  infix fun INSTEAD_OF(event: Delete) = DeleteTriggerStage(
    name = name,
    time = TriggerTime.INSTEAD_OF
  )
}

/**
 * Builder for SQL trigger of INSERT.
 */
class InsertTriggerStage internal constructor(
  private val name: String,
  private val time: TriggerTime
) {
  /**
   * Define the table or view whose INSERT runs the trigger.
   *
   * @param table Table of the inserted rows
   * @return SQL trigger builder
   * @throws IllegalArgumentException if [table] is aliased
   */
  @CheckResult
  infix fun <T : Table<*>> ON(table: T) = table
    .occurrence("new")
    .let { inserted ->
      TriggerOnStage(
        header = triggerHeader(
          name = name,
          time = time,
          event = TriggerEvent.INSERT,
          table = table,
          rows = listOf(inserted)
        ),
        rows = InsertedRows(inserted)
      )
    }
}

/**
 * Builder for SQL trigger of UPDATE.
 */
class UpdateTriggerStage internal constructor(
  private val name: String,
  private val time: TriggerTime
) {
  /**
   * Run the trigger only for statements that set the column.
   *
   * SQLite looks at the SET clause, not at the values: an entity operation sets every column. Compare `OLD` and
   * `NEW` in `WHEN` to react to changed values.
   *
   * @param column Column of the updated table
   * @return SQL trigger builder
   */
  @CheckResult
  infix fun <P> OF(column: Column<P, *, *, *, *, *, *>) = UpdateOfTriggerStage(
    name = name,
    time = time,
    columns = listOf(column)
  )

  /**
   * Run the trigger only for statements that set any of the columns.
   *
   * SQLite looks at the SET clause, not at the values: an entity operation sets every column. Compare `OLD` and
   * `NEW` in `WHEN` to react to changed values.
   *
   * @param first Column of the updated table
   * @param rest Additional columns of the updated table
   * @return SQL trigger builder
   */
  @CheckResult
  fun <P> OF(
    first: Column<P, *, *, *, *, *, *>,
    vararg rest: Column<P, *, *, *, *, *, *>
  ) = UpdateOfTriggerStage(
    name = name,
    time = time,
    columns = listOf(first, *rest)
  )

  /**
   * Define the table or view whose UPDATE runs the trigger.
   *
   * @param table Table of the updated rows
   * @return SQL trigger builder
   * @throws IllegalArgumentException if [table] is aliased
   */
  @CheckResult
  infix fun <T : Table<*>> ON(table: T) = updateTrigger(
    name = name,
    time = time,
    columns = emptyList(),
    table = table
  )
}

/**
 * Builder for SQL trigger of UPDATE that sets defined columns.
 */
class UpdateOfTriggerStage<P> internal constructor(
  private val name: String,
  private val time: TriggerTime,
  private val columns: List<Column<P, *, *, *, *, *, *>>
) {
  /**
   * Define the table or view whose UPDATE runs the trigger.
   *
   * @param table Table of the updated rows
   * @return SQL trigger builder
   * @throws IllegalArgumentException if [table] is aliased
   */
  @CheckResult
  infix fun <T : Table<P>> ON(table: T) = updateTrigger(
    name = name,
    time = time,
    columns = columns,
    table = table
  )
}

/**
 * Builder for SQL trigger of DELETE.
 */
class DeleteTriggerStage internal constructor(
  private val name: String,
  private val time: TriggerTime
) {
  /**
   * Define the table or view whose DELETE runs the trigger.
   *
   * @param table Table of the deleted rows
   * @return SQL trigger builder
   * @throws IllegalArgumentException if [table] is aliased
   */
  @CheckResult
  infix fun <T : Table<*>> ON(table: T) = table
    .occurrence("old")
    .let { deleted ->
      TriggerOnStage(
        header = triggerHeader(
          name = name,
          time = time,
          event = TriggerEvent.DELETE,
          table = table,
          rows = listOf(deleted)
        ),
        rows = DeletedRows(deleted)
      )
    }
}

/**
 * Rows and functions that the condition and the statements of an SQL trigger can use.
 */
sealed class TriggerRows {
  /** Undo the statement that ran the trigger and fail with a message. The transaction stays open. */
  val ABORT get() = RaiseError.ABORT

  /**
   * Stop the statement that ran the trigger and fail with a message, keeping the rows it already changed.
   *
   * A full-text index can miss the kept rows.
   */
  val FAIL get() = RaiseError.FAIL

  /** Roll back the current transaction and fail with a message. */
  val ROLLBACK get() = RaiseError.ROLLBACK

  /**
   * End the trigger without an error and skip the triggers that would run after it for the same row. In a `BEFORE`
   * trigger, also skip the row itself.
   */
  val IGNORE get() = RaiseIgnore

  /**
   * Create SQL statement that rejects the change that ran the trigger.
   *
   * The change fails with SQLite's constraint exception, which has the [message].
   *
   * Example:
   * ```
   * TRIGGER("keep_title") AFTER UPDATE ON BOOK WHEN { NEW.TITLE IS "" } BEGIN {
   *   RAISE(ABORT, "A book needs a title")
   * }
   * ```
   *
   * @param error [ABORT], [FAIL] or [ROLLBACK]
   * @param message Message of the exception
   * @return SQL statement of a trigger
   * @see [SQLite documentation: RAISE](https://www.sqlite.org/lang_createtrigger.html#raise)
   */
  @CheckResult
  fun RAISE(error: RaiseError, message: String): TriggerStatement = RaiseStatement(
    function = error.name,
    message = message
  )

  /**
   * Create SQL statement that ends the trigger and skips the triggers that would run after it for the same row. In a
   * `BEFORE` trigger, it also skips the row itself.
   *
   * Use `WHEN` to end only this trigger.
   *
   * The changed row count does not include a skipped row, so an entity operation handles it as a row that was not
   * written: `insert` fails and a bulk operation undoes all its rows, unless the conflict algorithm is
   * `CONFLICT_IGNORE`. A `persist` whose update is skipped inserts the entity instead, which fails, replaces the row
   * with `CONFLICT_REPLACE`, or stores a second row when the ID is generated. Use [ABORT] to protect rows that
   * `persist` writes.
   *
   * @param ignore [IGNORE]
   * @return SQL statement of a trigger
   * @see [SQLite documentation: RAISE](https://www.sqlite.org/lang_createtrigger.html#raise)
   */
  @CheckResult
  fun RAISE(ignore: RaiseIgnore): TriggerStatement = RaiseStatement("IGNORE")
}

/** Way in which `RAISE` fails the statement that ran an SQL trigger. */
enum class RaiseError {
  ABORT,
  FAIL,
  ROLLBACK
}

/** Way in which `RAISE` ends an SQL trigger without an error. */
object RaiseIgnore

/**
 * Row of an SQL trigger of INSERT.
 *
 * @property NEW The inserted row
 */
class InsertedRows<T : Table<*>> internal constructor(val NEW: T) : TriggerRows()

/**
 * Rows of an SQL trigger of UPDATE.
 *
 * @property OLD The row before the update
 * @property NEW The row after the update
 */
class UpdatedRows<T : Table<*>> internal constructor(
  val OLD: T,
  val NEW: T
) : TriggerRows()

/**
 * Row of an SQL trigger of DELETE.
 *
 * @property OLD The deleted row
 */
class DeletedRows<T : Table<*>> internal constructor(val OLD: T) : TriggerRows()

/**
 * Builder for SQL trigger body.
 */
open class TriggerBeginStage<S : TriggerRows> internal constructor(
  internal val header: TriggerHeader,
  internal val rows: S,
  private val condition: (() -> SqlExpression<Boolean, *, *>)?
) {
  /**
   * Define the statement that the trigger runs.
   *
   * Values are written into the trigger, so the statement cannot have parameters. A conflict algorithm of the
   * statement that ran the trigger replaces the one of this statement.
   *
   * Example:
   * ```
   * TRIGGER("count_book") AFTER INSERT ON BOOK BEGIN {
   *   UPDATE TABLE AUTHOR SET (AUTHOR.BOOKS to AUTHOR.BOOKS + 1) WHERE (AUTHOR.ID IS NEW.AUTHOR)
   * }
   * ```
   *
   * @param statement Function that creates the statement. It runs when the database opens
   * @return SQL trigger
   */
  @CheckResult
  @OverloadResolutionByLambdaReturnType
  infix fun BEGIN(statement: S.() -> TriggerStatement) = TriggerDefinition(
    header = header,
    condition = condition,
    body = { listOf(rows.statement()) }
  )

  /**
   * Define the statements that the trigger runs, in order.
   *
   * Values are written into the trigger, so the statements cannot have parameters. A conflict algorithm of the
   * statement that ran the trigger replaces the ones of these statements.
   *
   * Example:
   * ```
   * TRIGGER("move_book") AFTER UPDATE OF BOOK.AUTHOR ON BOOK BEGIN {
   *   listOf(
   *     UPDATE TABLE AUTHOR SET (AUTHOR.BOOKS to AUTHOR.BOOKS - 1) WHERE (AUTHOR.ID IS OLD.AUTHOR),
   *     UPDATE TABLE AUTHOR SET (AUTHOR.BOOKS to AUTHOR.BOOKS + 1) WHERE (AUTHOR.ID IS NEW.AUTHOR)
   *   )
   * }
   * ```
   *
   * @param statements Function that creates the statements. It runs when the database opens
   * @return SQL trigger
   */
  @CheckResult
  @JvmName("beginStatements")
  @OverloadResolutionByLambdaReturnType
  infix fun BEGIN(statements: S.() -> List<TriggerStatement>) = TriggerDefinition(
    header = header,
    condition = condition,
    body = { rows.statements() }
  )
}

/**
 * Builder for SQL trigger condition and body.
 */
class TriggerOnStage<S : TriggerRows> internal constructor(
  header: TriggerHeader,
  rows: S
) : TriggerBeginStage<S>(
  header = header,
  rows = rows,
  condition = null
) {
  /**
   * Run the trigger only for rows that match the condition.
   *
   * Example:
   * ```
   * TRIGGER("log_title") AFTER UPDATE ON BOOK WHEN { NEW.TITLE IS_DISTINCT_FROM OLD.TITLE } BEGIN {
   *   INSERT INTO TITLE_LOG COLUMNS TITLE_LOG.TITLE VALUES OLD.TITLE
   * }
   * ```
   *
   * @param condition Function that creates the condition. It runs when the database opens
   * @return SQL trigger builder
   */
  @CheckResult
  infix fun WHEN(condition: S.() -> SqlExpression<Boolean, *, *>) = TriggerBeginStage(
    header = header,
    rows = rows,
    condition = { rows.condition() }
  )
}

private fun <T : Table<*>> updateTrigger(
  name: String,
  time: TriggerTime,
  columns: List<Column<*, *, *, *, *, *, *>>,
  table: T
): TriggerOnStage<UpdatedRows<T>> {
  val old = table.occurrence("old")
  val new = table.occurrence("new")
  return TriggerOnStage(
    header = triggerHeader(
      name = name,
      time = time,
      event = TriggerEvent.UPDATE,
      table = table,
      rows = listOf(old, new),
      columns = columns
    ),
    rows = UpdatedRows(
      OLD = old,
      NEW = new
    )
  )
}

private fun triggerHeader(
  name: String,
  time: TriggerTime,
  event: TriggerEvent,
  table: Table<*>,
  rows: List<Table<*>>,
  columns: List<Column<*, *, *, *, *, *, *>> = emptyList()
): TriggerHeader {
  require(table.alias == null) { "Trigger tables cannot be aliased; use ${table.name} itself" }
  return TriggerHeader(
    name = name,
    time = time,
    event = event,
    columns = columns,
    table = table,
    rows = rows
  )
}

@Suppress("UNCHECKED_CAST")
private fun <T : Table<*>> T.occurrence(alias: String) = AS(alias) as T
