package com.siimkinks.sqlitemagic.internal.sql

import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.CteDeclaration
import com.siimkinks.sqlitemagic.DerivedEntity
import com.siimkinks.sqlitemagic.ExecutionReader
import com.siimkinks.sqlitemagic.ListValue
import com.siimkinks.sqlitemagic.SelectValue
import com.siimkinks.sqlitemagic.SqlExpression
import com.siimkinks.sqlitemagic.Table
import com.siimkinks.sqlitemagic.ValueLayout
import com.siimkinks.sqlitemagic.connection.PooledConnection
import com.siimkinks.sqlitemagic.entity
import kotlin.LazyThreadSafetyMode.PUBLICATION

internal const val ROWS_PER_LIST_STATEMENT = 16
private const val MAX_VARIABLES = 999

internal class OuterColumn(val key: Int) : QueryBinding

internal class OuterRow(
  val context: SqlRenderingContext,
  private val columns: OuterColumns
) {
  fun sees(table: Table<*>) = context.seesSource(table)

  fun column(field: ExpressionNode.Field, row: OuterRow) = OuterColumn(
    columns.keyOf(
      field = field,
      row = row.takeUnless { it === this }
    )
  )
}

private class RowColumn(
  val field: ExpressionNode.Field,
  val row: OuterRow?
)

internal class OuterColumns(
  private val context: SqlRenderingContext,
  private val values: List<SelectValue<*, *>>,
  private val layout: ValueLayout
) {
  private val columns = ArrayList<RowColumn>(1)
  private val positions = ArrayList<Int>(1)
  private val hidden = ArrayList<RowColumn>(1)

  fun keyOf(field: ExpressionNode.Field, row: OuterRow?): Int {
    val known = columns.indexOfFirst { it.row === row && it.field.isColumn(field) }
    if (known >= 0) {
      return known
    }
    val column = RowColumn(
      field = field,
      row = row
    )
    val selected = when (row) {
      null -> selectedPosition(field)
      else -> -1
    }
    columns += column
    positions += when {
      selected >= 0 -> selected
      else -> {
        require(row != null || !context.distinct || !context.hasSource(field.table)) {
          "A list of a SELECT DISTINCT uses $field, which is not selected; select it, since it decides which rows " +
              "are distinct"
        }
        hidden += column
        layout.width + hidden.lastIndex
      }
    }
    return columns.lastIndex
  }

  fun renderHidden(separated: Boolean) {
    if (separated && hidden.isNotEmpty()) {
      context.sql.append(", ")
    }
    context.renderList(hidden) { column ->
      when (column.row) {
        null -> column.field.render(context)
        else -> context.bindOuterColumn(
          field = column.field,
          row = column.row
        )
      }
    }
    if (!separated && hidden.isEmpty()) {
      context.sql.append("NULL")
    }
  }

  fun toPositions() = positions.toIntArray()

  private fun selectedPosition(field: ExpressionNode.Field): Int {
    values.forEachIndexed { slot, value ->
      val position = when (value) {
        is SqlExpression<*, *, *> -> when {
          (value.node as? ExpressionNode.Field)?.isColumn(field) == true -> layout.starts[slot]
          else -> -1
        }
        else -> entityPosition(
          slot = slot,
          field = field
        )
      }
      if (position >= 0) {
        return position
      }
    }
    return -1
  }

  private fun entityPosition(slot: Int, field: ExpressionNode.Field): Int {
    val entity = values[slot].entity
    val table = field.table
    val joined = when {
      entity !is Table<*> || entity === table -> null
      else -> layout
        .related(slot)
        ?.joined
        ?.firstOrNull { it.table === table }
    }
    val index = when {
      entity is DerivedEntity<*> && entity.occurrence === table -> entity.export.names.indexOf(field.name)
      entity === table || joined != null -> table.viewDefinition
        ?.columnNames
        ?.indexOf(field.name)
        ?: table
          .selectedEntityFields()
          .indexOfFirst { it.name == field.name }
      else -> -1
    }
    return when {
      index < 0 -> -1
      else -> index + (joined?.startIndex ?: layout.starts[slot])
    }
  }
}

internal class SelectedLists(
  val keyPositions: IntArray,
  val lists: Array<SelectedList>
)

internal class SelectedList(
  private val slot: Int,
  private val query: String,
  private val limited: Boolean,
  private val sources: IntArray,
  private val reader: ExecutionReader<*>
) {
  private val arms = (MAX_VARIABLES / (sources.size + 1))
    .coerceIn(
      minimumValue = 1,
      maximumValue = ROWS_PER_LIST_STATEMENT
    )

  private val united by lazy(PUBLICATION) {
    buildString((query.length + ARM_LENGTH) * arms) {
      repeat(arms) { arm ->
        if (arm != 0) {
          append(" UNION ALL ")
        }
        append("SELECT *, ")
        append(arm)
        append(" FROM (")
        append(query)
        if (!limited) {
          append(" LIMIT -1")
        }
        append(") WHERE ?")
      }
    }
  }

  fun load(execution: ListExecution, rows: List<ListedRow>) {
    for (first in rows.indices step arms) {
      loadRows(
        execution = execution,
        rows = rows,
        first = first,
        count = minOf(
          a = arms,
          b = rows.size - first
        )
      )
    }
  }

  private fun loadRows(
    execution: ListExecution,
    rows: List<ListedRow>,
    first: Int,
    count: Int
  ) {
    val single = count == 1
    execution.pooled.withStatement(
      when {
        single -> query
        else -> united
      }
    ) { statement ->
      var index = 0
      for (position in first..<first + count) {
        val row = rows[position]
        row.slots[slot] = ArrayList<Any?>()
        sources.forEach { source ->
          bindNativeValue(
            statement = statement,
            index = ++index,
            value = when {
              source < 0 -> row.keys[source.inv()]
              else -> execution.argument(source)
            }
          )
        }
        if (!single) {
          statement.bindLong(++index, 1L)
        }
      }
      val cursor = reader.cursor(
        statement = statement,
        execution = execution,
        parentColumn = when {
          single -> -1
          else -> statement.getColumnCount() - 1
        }
      )
      while (!execution.isDisposed() && cursor.step()) {
        @Suppress("UNCHECKED_CAST")
        (rows[first + cursor.parent].slots[slot] as ArrayList<Any?>).add(cursor.read())
      }
    }
  }
}

internal class ListedRow(
  statement: SQLiteStatement,
  val slots: Array<Any?>,
  val keys: Array<NativeValue>,
  val parent: Int
) : SQLiteStatement by statement

internal class ListExecution(
  val pooled: PooledConnection,
  private val arguments: List<NativeValue>,
  private val offset: Int,
  val rowsPerStatement: Int,
  val isDisposed: () -> Boolean
) {
  fun argument(source: Int) = arguments[offset + source]
}

internal fun SqlRenderingContext.renderLists(
  values: List<SelectValue<*, *>>,
  layout: ValueLayout,
  separated: Boolean
) {
  val columns = OuterColumns(
    context = this,
    values = values,
    layout = layout
  )
  val row = OuterRow(
    context = this,
    columns = columns
  )
  val lists = ArrayList<SelectedList>(1)
  values.forEachIndexed { slot, value ->
    if (value is ListValue<*>) {
      lists += prepareList(
        slot = slot,
        node = value.node,
        row = row
      )
    }
  }
  columns.renderHidden(separated)
  selectedLists = SelectedLists(
    keyPositions = columns.toPositions(),
    lists = lists.toTypedArray()
  )
}

private fun SqlRenderingContext.prepareList(
  slot: Int,
  node: SelectNode<*, *>,
  row: OuterRow,
  imported: List<CteDeclaration> = emptyList()
): SelectedList {
  val context = SqlRenderingContext(outer = row)
  node
    .copy(with = imported + node.with)
    .render(context)
  val required = visibleCtes.filter { it in imported || context.readsUndeclared(it) }
  if (required.size > imported.size) {
    return prepareList(
      slot = slot,
      node = node,
      row = row,
      imported = required
    )
  }
  return SelectedList(
    slot = slot,
    query = context.sql.toString(),
    limited = node.limit != null,
    sources = listSources(context.bindings),
    reader = node.selection.createExecutionReader(context)
  )
}

private fun SqlRenderingContext.listSources(bindings: List<QueryBinding>) = IntArray(bindings.size) { index ->
  when (val binding = bindings[index]) {
    is OuterColumn -> binding.key.inv()
    else -> addListBinding(binding)
  }
}

internal fun SQLiteStatement.nativeValue(column: Int): NativeValue = when (getColumnType(column)) {
  SQLITE_DATA_NULL -> NativeValue.Null
  SQLITE_DATA_INTEGER -> NativeValue.Integer(getLong(column))
  SQLITE_DATA_FLOAT -> NativeValue.Real(getDouble(column))
  SQLITE_DATA_BLOB -> NativeValue.Blob.owned(getBlob(column))
  else -> NativeValue.Text(getText(column))
}

private const val ARM_LENGTH = 48
