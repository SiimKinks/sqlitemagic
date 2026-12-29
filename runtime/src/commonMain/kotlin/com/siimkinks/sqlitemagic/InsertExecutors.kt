package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.BulkEntityOutcome.APPLIED
import com.siimkinks.sqlitemagic.BulkEntityOutcome.IGNORED
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_IGNORE
import com.siimkinks.sqlitemagic.connection.PooledConnection
import com.siimkinks.sqlitemagic.exception.OperationFailedException
import com.siimkinks.sqlitemagic.internal.EntityAdapter
import com.siimkinks.sqlitemagic.internal.EntityGeneratedIdAdapter
import com.siimkinks.sqlitemagic.internal.EntityIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityRecursiveAdapter
import com.siimkinks.sqlitemagic.internal.recursiveOrNull

internal object InsertExecutors {
  fun <M> execute(
    adapter: EntityAdapter<M>,
    entity: M,
    context: OperationContext
  ) = when (val recursiveAdapter = adapter.recursiveOrNull()) {
    null -> insert(
      adapter = adapter,
      recursiveAdapter = null,
      entity = entity,
      context = context
    )
    else -> context.executeInTransaction {
      insert(
        adapter = adapter,
        recursiveAdapter = recursiveAdapter,
        entity = entity,
        context = context
      )
    }
  }

  private fun <M> insert(
    adapter: EntityAdapter<M>,
    recursiveAdapter: EntityRecursiveAdapter<M>?,
    entity: M,
    context: OperationContext
  ): Long? {
    val relationshipsInserted = recursiveAdapter
      ?.insertRelationships(
        entity = entity,
        operations = RelationshipOperations(context)
      )
      ?: true
    val rowId = when {
      relationshipsInserted -> insertEntity(
        adapter = adapter,
        entity = entity,
        context = context
      )
      else -> null
    }
    if (rowId == null && context.conflictAlgorithm != CONFLICT_IGNORE) {
      throw OperationFailedException(
        when {
          relationshipsInserted -> "Failed to insert $entity"
          else -> "Failed to insert relationship for $entity"
        }
      )
    }
    if (rowId != null || recursiveAdapter != null) {
      context.sendTableTriggers(
        adapter = adapter,
        change = EntityChange.INSERT
      )
    }
    return rowId
  }

  fun <M> insertEntity(
    adapter: EntityAdapter<M>,
    entity: M,
    context: OperationContext,
    logOperation: Boolean = true
  ) = context.executeMutation(
    adapter = adapter,
    change = EntityChange.INSERT,
    operation = mutation@{
      if (logOperation) {
        context.logInsert(entity = entity)
      }
      val rowId = context.withInsertStatement(adapter.insertSql) { statement, pooled ->
        adapter.bindToInsertStatement(
          statement = statement,
          entity = entity,
          generatedRelationshipIds = context.generatedRelationshipIds
        )
        executeStatement(
          statement = statement,
          pooled = pooled,
          withoutRowId = adapter.withoutRowId,
          execution = this@mutation
        )
      }
      complete(
        adapter = adapter,
        entity = entity,
        rowId = rowId,
        logOperation = logOperation
      )
    }
  )

  fun <M> insertNotNullValues(
    adapter: EntityIdentityAdapter<M>,
    entity: M,
    context: OperationContext
  ) = context.executeMutation(
    adapter = adapter,
    change = EntityChange.INSERT,
    operation = mutation@{
      adapter.bindNotNullForInsert(
        entity = entity,
        values = context.bindValues,
        generatedRelationshipIds = context.generatedRelationshipIds
      )
      val rowId = context.withBoundInsertStatement(adapter.tableSource) { statement, pooled ->
        executeStatement(
          statement = statement,
          pooled = pooled,
          withoutRowId = adapter.withoutRowId,
          execution = this@mutation
        )
      }
      complete(
        adapter = adapter,
        entity = entity,
        rowId = rowId,
        logOperation = false
      )
    }
  )

  private fun executeStatement(
    statement: SQLiteStatement,
    pooled: PooledConnection,
    withoutRowId: Boolean,
    execution: EntityMutationExecution
  ) = when {
    withoutRowId -> when {
      execution.executeUpdateDelete(
        statement = statement,
        pooled = pooled
      ) > 0 -> 0L
      else -> null
    }
    else -> execution.executeInsert(
      statement = statement,
      pooled = pooled
    )
  }

  private fun <M> complete(
    adapter: EntityAdapter<M>,
    entity: M,
    rowId: Long?,
    logOperation: Boolean
  ): Long? {
    if (rowId != null && !adapter.withoutRowId) {
      (adapter as? EntityGeneratedIdAdapter<M>)?.assignGeneratedId(
        entity = entity,
        rowId = rowId
      )
    }
    if (logOperation) {
      logInsertId(rowId = rowId)
    }
    return rowId
  }

  fun <M> executeBulk(
    adapter: EntityAdapter<M>,
    entities: Iterable<M>,
    context: OperationContext,
    isCancelled: () -> Boolean
  ) = executeBulkOperation(
    adapter = adapter,
    change = EntityChange.INSERT,
    entities = entities,
    context = context,
    isCancelled = isCancelled,
    operation = { entity, entityContext ->
      val rowId = execute(
        adapter = adapter,
        entity = entity,
        context = entityContext
      )
      when (rowId) {
        null -> IGNORED
        else -> APPLIED
      }
    }
  )
}
