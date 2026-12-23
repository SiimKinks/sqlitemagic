package com.siimkinks.sqlitemagic

import android.database.sqlite.SQLiteDatabase.CONFLICT_ABORT
import android.database.sqlite.SQLiteDatabase.CONFLICT_NONE
import android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.entity.EntityPersistResult
import com.siimkinks.sqlitemagic.internal.EntityAdapter
import com.siimkinks.sqlitemagic.internal.EntityAdapterMetadata
import com.siimkinks.sqlitemagic.internal.EntityRecursiveAdapter
import com.siimkinks.sqlitemagic.internal.LogUtil.logDebug
import com.siimkinks.sqlitemagic.internal.MutableScatterMap
import com.siimkinks.sqlitemagic.internal.MutationResults
import com.siimkinks.sqlitemagic.internal.appendQuotedSqlIdentifier

internal data class OperationConfigurationSnapshot(
  val connection: DbConnectionImpl?,
  val conflictAlgorithm: Int = CONFLICT_NONE,
  val ignoreNullValues: Boolean = false
)

internal class OperationContext private constructor(
  val adapter: EntityAdapterMetadata,
  val configuration: OperationConfigurationSnapshot,
  val connection: DbConnectionImpl,
  private val sharedState: SharedState,
  val skipTableTriggers: Boolean
) {
  constructor(
    adapter: EntityAdapterMetadata,
    configuration: OperationConfigurationSnapshot
  ) : this(
    adapter = adapter,
    configuration = configuration,
    connection = configuration.connection.orDefault(),
    sharedState = SharedState(
      bindValuesCapacity = when {
        configuration.ignoreNullValues -> adapter.maxColumns
        else -> 0
      }
    ),
    skipTableTriggers = false
  )

  val conflictAlgorithm get() = configuration.conflictAlgorithm
  val ignoreNullValues get() = configuration.ignoreNullValues
  val bindValues get() = sharedState.bindValues
  private var rememberedRelationshipIds: MutableMap<String, Long>? = null
  val generatedRelationshipIds get() = rememberedRelationshipIds.orEmpty()

  fun rememberGeneratedId(columnName: String, rowId: Long?) {
    if (rowId == null) return
    val ids = rememberedRelationshipIds ?: HashMap<String, Long>().also { rememberedRelationshipIds = it }
    ids[columnName] = rowId
  }

  fun childWithoutTableTriggers() = OperationContext(
    adapter = adapter,
    configuration = configuration,
    connection = connection,
    sharedState = sharedState,
    skipTableTriggers = true
  )

  fun relationshipContext(
    adapter: EntityAdapterMetadata,
    ignoreNullValues: Boolean
  ) = OperationContext(
    adapter = adapter,
    configuration = when {
      ignoreNullValues == configuration.ignoreNullValues -> configuration
      else -> configuration.copy(ignoreNullValues = ignoreNullValues)
    },
    connection = connection,
    sharedState = sharedState,
    skipTableTriggers = true
  )

  val statementConflictAlgorithm
    get() = when (conflictAlgorithm) {
      CONFLICT_ABORT -> CONFLICT_NONE
      else -> conflictAlgorithm
    }

  inline fun <T> withInsertStatement(
    template: String,
    block: (SQLiteStatement, MutationResults) -> T
  ) = withStatement(
    sql = { insertSql(template) },
    block = block
  )

  inline fun <T> withUpdateStatement(
    template: String,
    default: Boolean,
    block: (SQLiteStatement, MutationResults) -> T
  ) = withStatement(
    sql = {
      updateSql(
        template = template,
        default = default
      )
    },
    block = block
  )

  fun insertSql(template: String) = entitySql().insert(
    template = template,
    conflictAlgorithm = statementConflictAlgorithm
  )

  fun updateSql(template: String, default: Boolean) = when {
    default -> entitySql().defaultUpdate(
      template = template,
      conflictAlgorithm = statementConflictAlgorithm
    )
    else -> entitySql().update(
      template = template,
      conflictAlgorithm = statementConflictAlgorithm
    )
  }

  fun deleteSql(columnName: String, count: Int) = when (count) {
    1 -> entitySql().deleteOne(
      tableSource = adapter.tableSource,
      columnName = columnName
    )
    else -> buildString {
      append("DELETE FROM ")
      append(adapter.tableSource)
      append(" WHERE ")
      appendQuotedSqlIdentifier(columnName)
      append(" IN (")
      appendPlaceholders(count)
      append(')')
    }
  }

  fun deleteTableSql() = entitySql().deleteTable(adapter.tableSource)

  inline fun <T> withStatement(
    sql: () -> String,
    block: (SQLiteStatement, MutationResults) -> T
  ) = connection.write { pooled ->
    pooled.withStatement(sql()) { statement ->
      block(statement, pooled.mutations)
    }
  }

  val inTransaction get() = sharedState.transactionDepth > 0

  fun entitySql() = connection.entitySql(
    moduleName = adapter.moduleName,
    tablePosition = adapter.tablePosition
  )

  fun sendTableTriggers(
    adapter: EntityAdapter<*>,
    deletes: Boolean = false
  ) {
    if (!skipTableTriggers) {
      publishTableTriggers(
        adapter = adapter,
        deletes = deletes
      )
    }
  }

  fun publishTableTriggers(
    adapter: EntityAdapter<*>,
    deletes: Boolean = false
  ) {
    when {
      deletes -> connection.sendDeleteTriggers(adapter.tableName)
      adapter is EntityRecursiveAdapter<*> -> when (conflictAlgorithm) {
        CONFLICT_REPLACE -> connection.sendReplaceTriggers(adapter.triggerTableNames)
        else -> connection.sendTableTriggers(adapter.triggerTableNames)
      }
      conflictAlgorithm == CONFLICT_REPLACE -> connection.sendDeleteTriggers(adapter.tableName)
      else -> connection.sendTableTrigger(adapter.tableName)
    }
  }

  inline fun <T> executeMutation(
    adapter: EntityAdapter<*>,
    deletes: Boolean = false,
    operation: EntityMutationExecution.() -> T
  ) = EntityMutationExecution().let { execution ->
    notifyingOnFailure(
      notify = {
        if (execution.possibleChanges) {
          publishTableTriggers(
            adapter = adapter,
            deletes = deletes
          )
        }
      },
      block = { execution.operation() }
    )
  }

  inline fun <T> executeInTransaction(crossinline operation: () -> T) = when {
    inTransaction -> operation()
    else -> executeInNewTransaction { operation() }
  }

  fun <T> executeInNewTransaction(operation: () -> T): T {
    sharedState.transactionDepth++
    return try {
      connection.atomically(
        operation = operation,
        keep = ::isSuccessful
      )
    } finally {
      sharedState.transactionDepth--
    }
  }

  private class SharedState(bindValuesCapacity: Int) {
    val bindValues = MutableScatterMap<String, Any>(initialCapacity = bindValuesCapacity)
    var transactionDepth = 0
  }
}

internal class EntityMutationExecution {
  var possibleChanges = false
    private set

  fun executeInsert(statement: SQLiteStatement, results: MutationResults): Long? {
    possibleChanges = true
    return results
      .executeInsert(statement)
      .also { possibleChanges = it != null }
  }

  fun executeUpdateDelete(statement: SQLiteStatement, results: MutationResults): Int {
    possibleChanges = true
    return results
      .executeUpdateDelete(statement)
      .also { possibleChanges = it > 0 }
  }
}

internal fun OperationContext.logInsert(entity: Any?) = logDebug {
  "INSERT\n  table: ${adapter.tableName}\n  object: $entity"
}

internal fun logInsertId(rowId: Long?) = logDebug { "INSERT id: $rowId" }

internal fun OperationContext.logUpdate(entity: Any?) = logDebug {
  "UPDATE\n  table: ${adapter.tableName}\n  object: $entity"
}

internal fun logUpdateRowsAffected(rowsAffected: Int) = logDebug { "UPDATE rows affected: $rowsAffected" }

internal fun OperationContext.logPersist(entity: Any?) = logDebug {
  "PERSIST\n  table: ${adapter.tableName}\n  object: $entity"
}

private fun isSuccessful(result: Any?) = when (result) {
  is Boolean -> result
  null, EntityPersistResult.Ignored -> false
  else -> true
}

internal fun logPersistUpdateFailed() = logDebug { "PERSIST update failed; trying insertion" }

internal fun logPersistInsertId(rowId: Long?) = logDebug { "PERSIST insert id: $rowId" }
