package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_IGNORE
import com.siimkinks.sqlitemagic.entity.EntityPersistResult
import com.siimkinks.sqlitemagic.exception.OperationFailedException
import com.siimkinks.sqlitemagic.internal.DeferredCompletion
import com.siimkinks.sqlitemagic.internal.EntityAdapter
import com.siimkinks.sqlitemagic.internal.EntityDefaultIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityRecursiveAdapter
import com.siimkinks.sqlitemagic.internal.EntityRelationshipOperations
import kotlin.coroutines.cancellation.CancellationException

internal class RelationshipOperations(
  private val context: OperationContext
) : EntityRelationshipOperations {
  val ignoreNullValues get() = context.ignoreNullValues

  override fun <M> insert(
    adapter: EntityDefaultIdentityAdapter<M>,
    entity: M,
    generatedIdColumnName: String?
  ): Boolean {
    val relationshipContext = context.relationshipContext(
      adapter = adapter,
      ignoreNullValues = false
    )
    val rowId = InsertExecutors.execute(
      adapter = adapter,
      entity = entity,
      context = relationshipContext
    ) ?: return false
    context.rememberGeneratedId(
      columnName = generatedIdColumnName,
      adapter = adapter,
      relationshipContext = relationshipContext,
      rowId = rowId
    )
    return true
  }

  override fun <M> update(
    adapter: EntityDefaultIdentityAdapter<M>,
    entity: M
  ) = UpdateExecutors.execute(
    adapter = adapter,
    entity = entity,
    context = context.relationshipContext(
      adapter = adapter,
      ignoreNullValues = false
    ),
    columnName = adapter.defaultIdentityColumnName
  )

  override fun <M> persist(
    adapter: EntityDefaultIdentityAdapter<M>,
    entity: M,
    generatedIdColumnName: String?
  ): Boolean {
    val relationshipContext = context.relationshipContext(
      adapter = adapter,
      ignoreNullValues = ignoreNullValues
    )
    val result = PersistExecutors.execute(
      adapter = adapter,
      entity = entity,
      context = relationshipContext,
      columnName = adapter.defaultIdentityColumnName
    )
    val rowId = when (result) {
      EntityPersistResult.Ignored -> return false
      EntityPersistResult.Updated -> null
      is EntityPersistResult.Inserted -> result.rowId
    }
    context.rememberGeneratedId(
      columnName = generatedIdColumnName,
      adapter = adapter,
      relationshipContext = relationshipContext,
      rowId = rowId
    )
    return true
  }
}

internal fun OperationContext.rememberGeneratedId(
  columnName: String?,
  adapter: EntityDefaultIdentityAdapter<*>,
  relationshipContext: OperationContext,
  rowId: Long?
) {
  if (columnName != null) {
    rememberGeneratedId(
      columnName = columnName,
      rowId = relationshipContext.generatedRelationshipIds[adapter.defaultIdentityColumnName] ?: rowId
    )
  }
}

internal enum class BulkOperationOutcome {
  APPLIED,
  EMPTY,
  IGNORED,
  FAILED
}

internal enum class BulkEntityOutcome {
  APPLIED,
  IGNORED,
  FAILED
}

internal fun <M> executeBulkOperation(
  adapter: EntityAdapter<M>,
  change: EntityChange,
  entities: Iterable<M>,
  context: OperationContext,
  isCancelled: () -> Boolean,
  operation: (M, OperationContext) -> BulkEntityOutcome
): BulkOperationOutcome {
  var outcome = BulkOperationOutcome.EMPTY
  val entityContext = context.childWithoutTableTriggers()

  fun executeEntities(): Boolean {
    for (entity in entities) {
      if (outcome == BulkOperationOutcome.EMPTY) {
        outcome = BulkOperationOutcome.IGNORED
      }
      if (isCancelled()) {
        throw CancellationException()
      }
      entityContext.forgetGeneratedIds()
      val entityOutcome = try {
        operation(entity, entityContext)
      } catch (exception: OperationFailedException) {
        if (context.conflictAlgorithm == CONFLICT_IGNORE) {
          throw exception
        }
        BulkEntityOutcome.FAILED
      }
      when (entityOutcome) {
        BulkEntityOutcome.APPLIED -> outcome = BulkOperationOutcome.APPLIED
        BulkEntityOutcome.IGNORED -> Unit
        BulkEntityOutcome.FAILED -> {
          outcome = BulkOperationOutcome.FAILED
          return false
        }
      }
    }
    if (isCancelled()) {
      throw CancellationException()
    }
    return outcome == BulkOperationOutcome.APPLIED
  }

  when {
    adapter is EntityRecursiveAdapter<*> && context.conflictAlgorithm == CONFLICT_IGNORE -> try {
      executeEntities()
    } finally {
      if (outcome == BulkOperationOutcome.APPLIED) {
        context.sendTableTriggers(
          adapter = adapter,
          change = change
        )
      }
    }
    else -> context.executeInTransaction {
      executeEntities().let { applied ->
        if (applied) {
          context.sendTableTriggers(
            adapter = adapter,
            change = change
          )
        }
        applied || outcome == BulkOperationOutcome.EMPTY
      }
    }
  }
  return outcome
}

internal fun deferredBulk(
  connection: DbConnectionImpl?,
  perform: (isCancelled: () -> Boolean) -> BulkOperationOutcome
) = DeferredCompletion(
  connection = connection,
  operation = { isCancelled -> perform(isCancelled) == BulkOperationOutcome.APPLIED },
  completion = { isCancelled ->
    try {
      when (perform(isCancelled)) {
        BulkOperationOutcome.FAILED -> OperationFailedException("Bulk operation failed")
        else -> null
      }
    } catch (exception: CancellationException) {
      exception
    }
  }
)
