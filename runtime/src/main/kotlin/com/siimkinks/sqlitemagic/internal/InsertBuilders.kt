package com.siimkinks.sqlitemagic.internal

import com.siimkinks.sqlitemagic.InsertExecutors
import com.siimkinks.sqlitemagic.OperationContext
import com.siimkinks.sqlitemagic.entity.EntityBulkInsertBuilder
import com.siimkinks.sqlitemagic.entity.EntityInsertBuilder
import com.siimkinks.sqlitemagic.entity.EntityInsertResult

@InternalSqliteMagicApi
class InsertBuilder<M>(
  adapter: EntityAdapter<M>,
  entity: M
) : OperationBuilder<EntityInsertBuilder>(adapter), EntityInsertBuilder {
  private val insert = { context: OperationContext ->
    val rowId = InsertExecutors.execute(
      adapter = adapter,
      entity = entity,
      context = context
    )
    when (rowId) {
      null -> EntityInsertResult.Ignored
      else -> EntityInsertResult.Inserted(adapter.insertedRowId(rowId))
    }
  }

  override fun execute() = perform(operation = insert)

  internal fun deferred() = defer(insert)
}

@InternalSqliteMagicApi
class BulkInsertBuilder<M>(
  adapter: EntityAdapter<M>,
  entities: Iterable<M>
) : OperationBuilder<EntityBulkInsertBuilder>(adapter), EntityBulkInsertBuilder {
  private val insert = { context: OperationContext, isCancelled: () -> Boolean ->
    InsertExecutors.executeBulk(
      adapter = adapter,
      entities = entities,
      context = context,
      isCancelled = isCancelled
    )
  }

  override fun execute() = executeBulk(insert)

  internal fun deferred() = deferBulk(insert)
}
