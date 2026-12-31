package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_ABORT
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_NONE
import com.siimkinks.sqlitemagic.connection.PooledConnection
import com.siimkinks.sqlitemagic.entity.EntityPersistResult
import com.siimkinks.sqlitemagic.internal.EntityAdapter
import com.siimkinks.sqlitemagic.internal.EntityAdapterMetadata
import com.siimkinks.sqlitemagic.internal.EntityIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityRecursiveAdapter
import com.siimkinks.sqlitemagic.internal.LogUtil.logDebug
import com.siimkinks.sqlitemagic.internal.LogUtil.loggingStatement
import com.siimkinks.sqlitemagic.internal.MutableScatterMap
import com.siimkinks.sqlitemagic.internal.UNKNOWN_ROW_COUNT
import com.siimkinks.sqlitemagic.internal.appendQuotedSqlIdentifier
import com.siimkinks.sqlitemagic.internal.sql.writeEffect

internal data class OperationConfigurationSnapshot(
  val connection: DbConnectionImpl?,
  val conflictAlgorithm: Int = CONFLICT_NONE,
  val ignoreNullValues: Boolean = false
)

internal enum class EntityChange {
  INSERT,
  UPDATE,
  DELETE
}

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

  fun forgetGeneratedIds() {
    rememberedRelationshipIds?.clear()
  }

  fun <M> hasIdentity(
    adapter: EntityIdentityAdapter<M>,
    entity: M,
    columnName: String
  ) = columnName in generatedRelationshipIds || adapter.hasIdentityValue(
    entity = entity,
    columnName = columnName
  )

  fun <M> identity(
    adapter: EntityIdentityAdapter<M>,
    entity: M,
    columnName: String
  ) = generatedRelationshipIds[columnName] ?: adapter.identity(
    entity = entity,
    columnName = columnName
  )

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
    block: (SQLiteStatement, PooledConnection) -> T
  ) = withStatement(
    sql = { insertSql(template) },
    block = block
  )

  inline fun <T> withUpdateStatement(
    template: String,
    default: Boolean,
    block: (SQLiteStatement, PooledConnection) -> T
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
    block: (SQLiteStatement, PooledConnection) -> T
  ) = connection.write { pooled ->
    val statementSql = sql()
    loggingMutation(statementSql) {
      pooled.withStatement(statementSql) { statement ->
        block(statement, pooled)
      }
    }
  }

  inline fun <T> withQuery(
    sql: () -> String,
    cache: Boolean = true,
    rowCount: (T) -> Int = { UNKNOWN_ROW_COUNT },
    block: (SQLiteStatement) -> T
  ) = connection.write { pooled ->
    val querySql = sql()
    loggingStatement(
      label = "QUERY",
      sql = querySql,
      rowCount = rowCount
    ) {
      pooled.withStatement(
        sql = querySql,
        cache = cache,
        block = block
      )
    }
  }

  val inTransaction get() = sharedState.transactionDepth > 0

  fun entitySql() = connection.entitySql(
    moduleName = adapter.moduleName,
    tablePosition = adapter.tablePosition
  )

  fun sendTableTriggers(
    adapter: EntityAdapter<*>,
    change: EntityChange
  ) {
    if (!skipTableTriggers) {
      publishTableTriggers(
        adapter = adapter,
        change = change
      )
    }
  }

  fun publishTableTriggers(
    adapter: EntityAdapter<*>,
    change: EntityChange
  ) {
    val effect = effect(change)
    val assignedColumns = when (change) {
      EntityChange.UPDATE -> EntityUpdateColumns
      else -> null
    }
    when {
      change != EntityChange.DELETE && adapter is EntityRecursiveAdapter<*> -> connection.sendTableTriggers(
        tables = adapter.triggerTableNames,
        effect = effect,
        assignedColumns = assignedColumns
      )
      else -> connection.sendTableTrigger(
        table = adapter.tableName,
        effect = effect,
        assignedColumns = assignedColumns
      )
    }
  }

  private fun effect(change: EntityChange) = when (change) {
    EntityChange.DELETE -> TableEffect.DELETE
    else -> writeEffect(conflictAlgorithm)
  }

  inline fun <T> executeMutation(
    adapter: EntityAdapter<*>,
    change: EntityChange,
    operation: EntityMutationExecution.() -> T
  ): T {
    val execution = EntityMutationExecution(
      tracksChanges = !inTransaction && connection.mayChangeUnreported(
        table = adapter.tableName,
        effect = effect(change)
      )
    )
    val result = notifyingOnFailure(
      notify = {
        if (execution.possibleChanges && !inTransaction) {
          publishTableTriggers(
            adapter = adapter,
            change = change
          )
        }
      },
      block = { execution.operation() }
    )
    if (execution.changedUnreported) {
      publishTableTriggers(
        adapter = adapter,
        change = change
      )
    }
    return result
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

internal class EntityMutationExecution(private val tracksChanges: Boolean) {
  var possibleChanges = false
    private set
  var changedUnreported = false
    private set

  fun executeInsert(statement: SQLiteStatement, pooled: PooledConnection) = execute(
    pooled = pooled,
    reported = { it != null },
    mutation = { pooled.mutations.executeInsert(statement) }
  )

  fun executeUpdateDelete(statement: SQLiteStatement, pooled: PooledConnection) = execute(
    pooled = pooled,
    reported = { it > 0 },
    mutation = { pooled.mutations.executeUpdateDelete(statement) }
  )

  private inline fun <T> execute(
    pooled: PooledConnection,
    reported: (T) -> Boolean,
    mutation: () -> T
  ): T {
    possibleChanges = true
    val result = pooled.trackingChanges(
      tracked = tracksChanges,
      reported = reported,
      onUnreported = { changedUnreported = true },
      block = mutation
    )
    possibleChanges = changedUnreported || reported(result)
    return result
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
