package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.BulkEntityOutcome.APPLIED
import com.siimkinks.sqlitemagic.BulkEntityOutcome.FAILED
import com.siimkinks.sqlitemagic.BulkEntityOutcome.IGNORED
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_IGNORE
import com.siimkinks.sqlitemagic.internal.EntityDefaultIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityRecursiveAdapter
import com.siimkinks.sqlitemagic.internal.recursiveOrNull

internal object UpdateExecutors {
  fun <M> execute(
    adapter: EntityIdentityAdapter<M>,
    entity: M,
    context: OperationContext,
    columnName: String
  ) = when (val recursiveAdapter = adapter.recursiveOrNull()) {
    null -> updateEntity(
      adapter = adapter,
      entity = entity,
      context = context,
      columnName = columnName
    )
      .also { updated ->
        if (updated) {
          context.sendTableTriggers(
            adapter = adapter,
            change = EntityChange.UPDATE
          )
        }
      }
    else -> context.executeInTransaction {
      updateRecursively(
        adapter = adapter,
        recursiveAdapter = recursiveAdapter,
        entity = entity,
        context = context,
        columnName = columnName
      )
    }
  }

  private fun <M> updateRecursively(
    adapter: EntityIdentityAdapter<M>,
    recursiveAdapter: EntityRecursiveAdapter<M>,
    entity: M,
    context: OperationContext,
    columnName: String
  ) = updateEntity(
    adapter = adapter,
    entity = entity,
    context = context,
    columnName = columnName
  ) && recursiveAdapter
    .updateRelationships(
      entity = entity,
      operations = RelationshipOperations(context)
    )
    .also { relationshipsUpdated ->
      if (relationshipsUpdated || context.conflictAlgorithm == CONFLICT_IGNORE) {
        context.sendTableTriggers(
          adapter = adapter,
          change = EntityChange.UPDATE
        )
      }
    }

  fun <M> updateEntity(
    adapter: EntityIdentityAdapter<M>,
    entity: M,
    context: OperationContext,
    columnName: String,
    logOperation: Boolean = true
  ): Boolean {
    val rowsAffected = context.executeMutation(
      adapter = adapter,
      change = EntityChange.UPDATE,
      operation = {
        if (logOperation) {
          context.logUpdate(entity = entity)
        }
        val rowsAffected = when {
          context.ignoreNullValues -> updateNotNullValues(
            adapter = adapter,
            entity = entity,
            context = context,
            columnName = columnName
          )
          else -> updateAllValues(
            adapter = adapter,
            entity = entity,
            context = context,
            columnName = columnName
          )
        }
        if (logOperation) {
          logUpdateRowsAffected(rowsAffected = rowsAffected)
        }
        rowsAffected
      }
    )
    return rowsAffected > 0
  }

  private fun <M> EntityMutationExecution.updateNotNullValues(
    adapter: EntityIdentityAdapter<M>,
    entity: M,
    context: OperationContext,
    columnName: String
  ): Int {
    adapter.bindNotNullForUpdate(
      entity = entity,
      values = context.bindValues,
      columnName = columnName,
      generatedRelationshipIds = context.generatedRelationshipIds
    )
    return context.withBoundUpdateStatement(
      tableSource = adapter.tableSource,
      resolutionColumn = columnName,
      resolutionValue = context.generatedRelationshipIds[columnName] ?: adapter.identity(
        entity = entity,
        columnName = columnName
      ),
      block = this::executeUpdateDelete
    )
  }

  private fun <M> EntityMutationExecution.updateAllValues(
    adapter: EntityIdentityAdapter<M>,
    entity: M,
    context: OperationContext,
    columnName: String
  ) = context.withUpdateStatement(
    template = adapter.updateStatementSql(columnName),
    default = adapter is EntityDefaultIdentityAdapter<*> && columnName == adapter.defaultIdentityColumnName
  ) { statement, pooled ->
    adapter.bindToUpdateStatement(
      statement = statement,
      entity = entity,
      columnName = columnName,
      generatedRelationshipIds = context.generatedRelationshipIds
    )
    executeUpdateDelete(
      statement = statement,
      pooled = pooled
    )
  }

  fun <M> executeBulk(
    adapter: EntityIdentityAdapter<M>,
    entities: Iterable<M>,
    columnName: String,
    context: OperationContext,
    isCancelled: () -> Boolean
  ) = executeBulkOperation(
    adapter = adapter,
    change = EntityChange.UPDATE,
    entities = entities,
    context = context,
    isCancelled = isCancelled,
    operation = { entity, entityContext ->
      val entityUpdated = execute(
        adapter = adapter,
        entity = entity,
        context = entityContext,
        columnName = columnName
      )
      when {
        entityUpdated -> APPLIED
        context.conflictAlgorithm == CONFLICT_IGNORE -> IGNORED
        else -> FAILED
      }
    }
  )
}
