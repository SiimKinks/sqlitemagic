package com.siimkinks.sqlitemagic.internal

import com.siimkinks.sqlitemagic.OperationContext
import com.siimkinks.sqlitemagic.ReplaceAllExecutor
import com.siimkinks.sqlitemagic.SqlExpression
import com.siimkinks.sqlitemagic.Table
import com.siimkinks.sqlitemagic.Unique
import com.siimkinks.sqlitemagic.entity.EntityReplaceAllBuilder
import com.siimkinks.sqlitemagic.entity.EntityReplaceAllByColumnBuilder
import com.siimkinks.sqlitemagic.internal.sql.MutationNode

@InternalSqliteMagicApi
class ReplaceAllBuilder<M>(
  private val adapter: EntityDefaultIdentityAdapter<M>,
  table: Table<M>,
  private val entities: Collection<M>
) : DefaultIdentityBuilder<EntityReplaceAllBuilder, M>(adapter), EntityReplaceAllBuilder {
  private var unmatchedRows = MutationNode.delete(table)

  override fun where(predicate: SqlExpression<Boolean, *, *>) =
    apply { unmatchedRows = unmatchedRows.copy(where = predicate.node) }

  override fun execute() = executeCancellable(replaceAll(identityColumnName()))

  internal fun deferred() = deferCancellable(replaceAll(identityColumnName()))

  private fun replaceAll(columnName: String) = replaceAll(
    adapter = adapter,
    entities = entities,
    unmatchedRows = unmatchedRows,
    columnName = columnName
  )
}

@InternalSqliteMagicApi
class ReplaceAllByColumnBuilder<M>(
  private val adapter: EntityIdentityAdapter<M>,
  table: Table<M>,
  private val entities: Collection<M>
) : OperationBuilder<EntityReplaceAllByColumnBuilder<M>>(adapter), EntityReplaceAllByColumnBuilder<M> {
  private var unmatchedRows = MutationNode.delete(table)

  override fun where(predicate: SqlExpression<Boolean, *, *>) =
    apply { unmatchedRows = unmatchedRows.copy(where = predicate.node) }

  override fun execute(byColumn: Unique<M>) = executeCancellable(replaceAll(byColumn))

  internal fun deferred(byColumn: Unique<M>) = deferCancellable(replaceAll(byColumn))

  private fun replaceAll(byColumn: Unique<M>) = replaceAll(
    adapter = adapter,
    entities = entities,
    unmatchedRows = unmatchedRows,
    columnName = adapter.identityColumnName(byColumn)
  )
}

private fun <M> replaceAll(
  adapter: EntityIdentityAdapter<M>,
  entities: Collection<M>,
  unmatchedRows: MutationNode<*>,
  columnName: String
) = { context: OperationContext, isCancelled: () -> Boolean ->
  context.executeInNewTransaction {
    ReplaceAllExecutor(
      adapter = adapter,
      entities = entities,
      unmatchedRows = unmatchedRows,
      columnName = columnName,
      context = context,
      isCancelled = isCancelled
    )
      .execute()
  }
}
