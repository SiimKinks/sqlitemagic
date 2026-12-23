package com.siimkinks.sqlitemagic

import android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE
import com.siimkinks.sqlitemagic.BulkEntityOutcome.APPLIED
import com.siimkinks.sqlitemagic.BulkEntityOutcome.IGNORED
import com.siimkinks.sqlitemagic.entity.EntityPersistResult
import com.siimkinks.sqlitemagic.exception.OperationFailedException
import com.siimkinks.sqlitemagic.internal.EntityIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityRecursiveAdapter
import com.siimkinks.sqlitemagic.internal.insertedRowId
import com.siimkinks.sqlitemagic.internal.recursiveOrNull

internal object PersistExecutors {
  fun <M> execute(
    adapter: EntityIdentityAdapter<M>,
    entity: M,
    context: OperationContext,
    columnName: String
  ) = when (val recursiveAdapter = adapter.recursiveOrNull()) {
    null -> persist(
      adapter = adapter,
      recursiveAdapter = null,
      entity = entity,
      context = context,
      columnName = columnName
    )
    else -> context.executeInTransaction {
      persist(
        adapter = adapter,
        recursiveAdapter = recursiveAdapter,
        entity = entity,
        context = context,
        columnName = columnName
      )
    }
  }

  private fun <M> persist(
    adapter: EntityIdentityAdapter<M>,
    recursiveAdapter: EntityRecursiveAdapter<M>?,
    entity: M,
    context: OperationContext,
    columnName: String
  ): EntityPersistResult {
    val relationshipsPersisted = recursiveAdapter
      ?.persistRelationships(
        entity = entity,
        operations = RelationshipOperations(context)
      )
      ?: true
    return when {
      !relationshipsPersisted -> {
        if (context.conflictAlgorithm != CONFLICT_IGNORE) {
          throw OperationFailedException("Failed to persist relationship for $entity")
        }
        context.sendTableTriggers(adapter)
        EntityPersistResult.Ignored
      }
      else -> {
        context.logPersist(entity = entity)
        val hasIdentityValue = columnName in context.generatedRelationshipIds || adapter.hasIdentityValue(
          entity = entity,
          columnName = columnName
        )
        val updated = hasIdentityValue && UpdateExecutors.updateEntity(
          adapter = adapter,
          entity = entity,
          context = context,
          columnName = columnName,
          standalone = false
        )
        when {
          updated -> {
            context.sendTableTriggers(adapter)
            EntityPersistResult.Updated
          }
          else -> {
            logPersistUpdateFailed()
            val rowId = when {
              context.ignoreNullValues -> InsertExecutors.insertNotNullValues(
                adapter = adapter,
                entity = entity,
                context = context
              )
              else -> InsertExecutors.insertEntity(
                adapter = adapter,
                entity = entity,
                context = context,
                logOperation = false
              )
            }
            if (rowId == null && context.conflictAlgorithm != CONFLICT_IGNORE) {
              throw OperationFailedException("Failed to persist $entity")
            }
            if (rowId != null || recursiveAdapter != null) {
              context.sendTableTriggers(adapter)
            }
            when (rowId) {
              null -> EntityPersistResult.Ignored
              else -> {
                val insertedRowId = adapter.insertedRowId(rowId)
                logPersistInsertId(rowId = insertedRowId)
                EntityPersistResult.Inserted(insertedRowId)
              }
            }
          }
        }
      }
    }
  }

  fun <M> executeBulk(
    adapter: EntityIdentityAdapter<M>,
    entities: Iterable<M>,
    columnName: String,
    context: OperationContext,
    isCancelled: () -> Boolean
  ) = executeBulkOperation(
    adapter = adapter,
    entities = entities,
    context = context,
    isCancelled = isCancelled,
    operation = { entity ->
      val result = execute(
        adapter = adapter,
        entity = entity,
        context = context.childWithoutTableTriggers(),
        columnName = columnName
      )
      when (result) {
        EntityPersistResult.Ignored -> IGNORED
        else -> APPLIED
      }
    }
  )
}
