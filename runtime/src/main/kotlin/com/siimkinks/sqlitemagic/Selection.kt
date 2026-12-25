package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.internal.RelatedEntities
import com.siimkinks.sqlitemagic.internal.ValueRead
import com.siimkinks.sqlitemagic.internal.sql.ExpressionNode
import com.siimkinks.sqlitemagic.internal.sql.ListExecution
import com.siimkinks.sqlitemagic.internal.sql.RelationshipPlanner
import com.siimkinks.sqlitemagic.internal.sql.SqlRenderingContext
import com.siimkinks.sqlitemagic.internal.sql.derivedOutputName
import com.siimkinks.sqlitemagic.internal.sql.fieldOutputName

/**
 * Selection of SQL SELECT statement: the selected columns and how they are read.
 *
 * @param T Row type
 */
abstract class Selection<out T> internal constructor() {
  internal abstract fun render(context: SqlRenderingContext)

  internal abstract fun createExecutionReader(context: SqlRenderingContext): ExecutionReader<T>

  internal open fun forEachField(action: (ExpressionNode.Field) -> Unit) = Unit

  internal open fun forEachEntityValue(action: (Table<*>) -> Unit) = Unit

  internal open fun planRelatedEntities(planner: RelationshipPlanner): RelatedEntities? = null

  internal open fun planValues(planner: RelationshipPlanner?): ValueLayout? = null

  internal open val exportedValues: List<SqlExpression<*, *, *>?> get() = emptyList()

  internal open val exportedNames: List<String>
    get() = exportedValues.mapIndexed { index, value ->
      derivedOutputName(
        expression = checkNotNull(value),
        index = index
      )
    }

  internal open val exportedEntities: List<ExportedEntity> get() = emptyList()

  internal open val selectedValues: List<SelectValue<*, *>> get() = emptyList()

  internal open fun widenedIndex(selected: SqlExpression<*, *, *>) = -1

  internal open val mappedWithFunction get() = false

  internal open val hasLists get() = false

  internal fun exportedName(index: Int) = exportedNames[index]

  internal open fun exportOwner(column: Int) = "selected value ${column + 1} (${exportedValues[column]})"
}

internal fun SqlRenderingContext.renderOutput(expression: SqlExpression<*, *, *>) {
  if (expression.nullness == Required && !nested) {
    expression.node
      .outerJoinNull(this)
      ?.let { field ->
        val output = fieldOutputName(
          table = field.table,
          name = field.name
        )
        val cause = when {
          field.widened -> "a compound with a nullable arm can make it NULL"
          else -> "an outer join can leave it NULL"
        }
        throw IllegalArgumentException("$output is NOT NULL but $cause; select the field with .nullable()")
      }
  }
  appendOutput(expression)
}

internal inline fun SqlRenderingContext.requireNotNullExtended(source: Table<*>, message: () -> String) = require(
  value = nested || !isNullExtended(source),
  lazyMessage = message
)

internal fun SqlRenderingContext.requireEntityNotNullExtended(table: Table<*>) = requireNotNullExtended(table) {
  "An outer join can leave the ${table.referenceName} entity NULL; select its fields with .nullable()"
}

internal fun SqlRenderingContext.requireEntityValueNotNullExtended(entity: EntityValue<*>) {
  val source = when (entity) {
    is Table<*> -> entity
    is DerivedEntity<*> -> entity.occurrence
  }
  requireNotNullExtended(source) {
    "An outer join can leave the ${entity.label} NULL; select ${entity.reference}.nullable()"
  }
}

internal fun SqlRenderingContext.appendOutput(expression: SqlExpression<*, *, *>) {
  expression.node.render(this)
  nameOutput(expression)
}

internal fun interface ExecutionReader<out T> {
  fun open(): ValueRead<T>

  fun cursor(
    statement: SQLiteStatement,
    execution: ListExecution,
    parentColumn: Int = -1,
    chunkSize: Int = execution.rowsPerStatement
  ): RowCursor<T> = StatementCursor(
    statement = statement,
    read = open(),
    parentColumn = parentColumn
  )
}
