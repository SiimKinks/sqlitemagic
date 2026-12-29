package com.siimkinks.sqlitemagic.internal.sql

import com.siimkinks.sqlitemagic.AssignedColumns
import com.siimkinks.sqlitemagic.Column
import com.siimkinks.sqlitemagic.CompiledMutation
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_REPLACE
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_VALUES
import com.siimkinks.sqlitemagic.DbConnectionImpl
import com.siimkinks.sqlitemagic.MutationQuery
import com.siimkinks.sqlitemagic.MutationStatement
import com.siimkinks.sqlitemagic.ParameterAssignment
import com.siimkinks.sqlitemagic.ReferencedTable
import com.siimkinks.sqlitemagic.SqlExpression
import com.siimkinks.sqlitemagic.Table
import com.siimkinks.sqlitemagic.TableEffect

internal data class MutationNode<H : MutationHead>(
  val head: H,
  val where: ExpressionNode? = null,
  val connection: DbConnectionImpl? = null,
  val parameterValues: List<ParameterAssignment> = emptyList()
) : SqlRenderable {
  override fun render(context: SqlRenderingContext) {
    head.render(context)
    if (where != null) {
      context.sql.append(" WHERE ")
      where.render(context)
    }
  }

  fun filtered(predicate: SqlExpression<Boolean, *, *>): MutationQuery = MutationStatement(copy(where = predicate.node))

  companion object {
    fun update(table: Table<*>, conflictAlgorithm: Int) = MutationNode(
      head = UpdateHead(
        table = mutationTarget(table),
        conflictAlgorithm = conflictAlgorithm,
        assignments = emptyList()
      )
    )

    fun delete(table: Table<*>) = MutationNode(head = DeleteHead(mutationTarget(table)))

    fun insert(table: Table<*>, conflictAlgorithm: Int) = MutationNode(
      head = InsertHead(
        table = table.also {
          require(it.alias == null) { "INSERT targets cannot be aliased; use ${it.name} itself" }
        },
        conflictAlgorithm = conflictAlgorithm,
        columns = emptyArray(),
        rows = emptyList()
      )
    )

    private fun mutationTarget(table: Table<*>) = table.also {
      require(it.alias == null) {
        "UPDATE and DELETE targets cannot be aliased; use ${it.name} itself and alias inner queries instead"
      }
    }
  }
}

internal fun MutationNode<UpdateHead>.withAssignment(
  column: Column<*, *, *, *, *, *, *>,
  value: ExpressionNode
): MutationNode<UpdateHead> {
  require(column.table === head.table) {
    "SET target ${column.name} must be a field of the updated ${head.table.name} occurrence"
  }
  return copy(
    head = head.with(
      ColumnAssignment(
        column = column,
        value = value
      )
    )
  )
}

internal sealed interface MutationHead : SqlRenderable {
  val table: Table<*>
  val effect: TableEffect
  val assignedColumns: AssignedColumns? get() = null
  val cache get() = true
  val skipped get() = false
}

internal fun writeEffect(conflictAlgorithm: Int) = when (conflictAlgorithm) {
  CONFLICT_REPLACE -> TableEffect.REPLACE
  else -> TableEffect.WRITE
}

internal class UpdateHead(
  override val table: Table<*>,
  private val conflictAlgorithm: Int,
  private val assignments: List<ColumnAssignment>
) : MutationHead, AssignedColumns {
  override val effect get() = writeEffect(conflictAlgorithm)

  override val assignedColumns get() = this

  override fun changeKeysOf(referenced: ReferencedTable) = assignments.changeKeysOf(referenced)

  override fun render(context: SqlRenderingContext) {
    context.addSource(table)
    context.sql
      .append("UPDATE")
      .append(CONFLICT_VALUES[conflictAlgorithm])
      .append(' ')
    context.appendTarget(table)
    context.sql.append(" SET ")
    context.renderAssignments(assignments)
  }

  fun with(assignment: ColumnAssignment) = UpdateHead(
    table = table,
    conflictAlgorithm = conflictAlgorithm,
    assignments = assignments + assignment
  )
}

internal class DeleteHead(override val table: Table<*>) : MutationHead {
  override val effect get() = TableEffect.DELETE

  override fun render(context: SqlRenderingContext) {
    context.addSource(table)
    context.sql.append("DELETE FROM ")
    context.appendTarget(table)
  }
}

internal fun SqlRenderingContext.renderAssignments(assignments: List<ColumnAssignment>) =
    renderList(assignments) { assignment ->
      sql
        .append(assignment.quotedName)
        .append(" = ")
      assignment.value.render(this)
    }

internal fun List<ColumnAssignment>.changeKeysOf(referenced: ReferencedTable) = any {
  it.columnName in referenced.watchedColumns
}

internal class ColumnAssignment(
  column: Column<*, *, *, *, *, *, *>,
  val value: ExpressionNode
) {
  val columnName = column.name
  val quotedName = column.quotedName
}

internal fun compileMutation(
  renderable: SqlRenderable,
  connection: DbConnectionImpl?,
  tables: Array<out String>,
  effect: TableEffect = TableEffect.WRITE,
  assignedColumns: AssignedColumns? = null,
  throughView: Boolean = false,
  parameterValues: List<ParameterAssignment> = emptyList(),
  cache: Boolean = true,
  skipped: Boolean = false,
  prelude: List<String> = emptyList()
) = prepareQuery(
  renderable = renderable,
  connection = connection
)
  .let { prepared ->
    CompiledMutation(
      prepared = prepared,
      arguments = prepared.bind(parameterValues),
      tables = tables,
      effect = effect,
      assignedColumns = assignedColumns,
      throughView = throughView,
      cache = cache,
      skipped = skipped,
      prelude = prelude
    )
  }
