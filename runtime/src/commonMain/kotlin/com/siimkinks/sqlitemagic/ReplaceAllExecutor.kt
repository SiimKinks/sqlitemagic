package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.connection.PooledConnection
import com.siimkinks.sqlitemagic.entity.EntityPersistResult
import com.siimkinks.sqlitemagic.entity.EntityReplaceAllResult
import com.siimkinks.sqlitemagic.exception.OperationFailedException
import com.siimkinks.sqlitemagic.internal.EntityDefaultIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityGeneratedIdAdapter
import com.siimkinks.sqlitemagic.internal.EntityIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityRelationshipOperations
import com.siimkinks.sqlitemagic.internal.LogUtil.loggingStatement
import com.siimkinks.sqlitemagic.internal.MutableScatterMap
import com.siimkinks.sqlitemagic.internal.MutableScatterSet
import com.siimkinks.sqlitemagic.internal.ScatterMap
import com.siimkinks.sqlitemagic.internal.ScatterSet
import com.siimkinks.sqlitemagic.internal.SqlUtil.quoteSqlIdentifier
import com.siimkinks.sqlitemagic.internal.insertedRowId
import com.siimkinks.sqlitemagic.internal.queryLong
import com.siimkinks.sqlitemagic.internal.recursiveOrNull
import com.siimkinks.sqlitemagic.internal.sql.ExpressionNode
import com.siimkinks.sqlitemagic.internal.sql.MutationNode
import com.siimkinks.sqlitemagic.internal.sql.NativeValue
import com.siimkinks.sqlitemagic.internal.sql.SqlRenderable
import com.siimkinks.sqlitemagic.internal.sql.bindNativeValue
import com.siimkinks.sqlitemagic.internal.sql.bindNativeValues
import com.siimkinks.sqlitemagic.internal.sql.nativeValue
import com.siimkinks.sqlitemagic.internal.sql.prepareQuery
import kotlin.coroutines.cancellation.CancellationException

private const val SAME_VALUES = 1L
private const val NO_STORED_ROW = -1L
private const val DELETED_IDENTITIES = "temp.sqlitemagic_deleted_identities"

internal class ReplaceAllExecutor<M>(
  private val adapter: EntityIdentityAdapter<M>,
  private val entities: Collection<M>,
  private val unmatchedRows: MutationNode<*>,
  private val columnName: String,
  private val context: OperationContext,
  private val isCancelled: () -> Boolean
) {
  private val connection = context.connection
  private val storedRows = StoredRows(
    adapter = adapter,
    columnName = columnName,
    entities = entities,
    context = context
  )
  private val writer = ChangedEntityWriter(storedRows)
  private var deletionChangedRows = false

  fun execute(): EntityReplaceAllResult {
    val result = when {
      entities.isEmpty() -> EntityReplaceAllResult(
        inserted = 0,
        updated = 0,
        deleted = delete(unmatchedRows),
        unchanged = 0
      )
      else -> replaceAll()
    }
    checkNotCancelled()
    sendTableTriggers()
    return result
  }

  private fun replaceAll(): EntityReplaceAllResult {
    val deletesLast = connection.deletionReaches(
      table = adapter.tableName,
      writtenTables = adapter.recursiveOrNull()?.triggerTableNames ?: arrayOf(adapter.tableName)
    )
    val unmatched = storedRows.read(unmatchedRows)
    var deleted = when {
      unmatched.remove(NativeValue.Null) -> deleteWithoutIdentity()
      else -> 0
    }
    if (!deletesLast) {
      deleted += delete(unmatched)
    }
    if (deletionChangedRows) {
      storedRows.forgetChangedByDeleting()
    }
    var inserted = 0
    var updated = 0
    for ((index, entity) in entities.withIndex()) {
      checkNotCancelled()
      context.forgetGeneratedIds()
      val written = writer.write(
        rows = storedRows.listed,
        position = storedRows.position(index),
        entity = entity,
        context = context
      )
      when (written) {
        null -> Unit
        EntityPersistResult.Updated -> updated++
        else -> inserted++
      }
      if (deletesLast && unmatched.isNotEmpty()) {
        unmatched.removeIdentity(entity)
      }
    }
    if (deletesLast) {
      deleted += delete(unmatched)
    }
    return EntityReplaceAllResult(
      inserted = inserted,
      updated = updated,
      deleted = deleted,
      unchanged = entities.size - inserted - updated
    )
  }

  private fun checkNotCancelled() {
    if (isCancelled()) {
      throw CancellationException()
    }
  }

  private fun MutableScatterSet<NativeValue>.removeIdentity(entity: M) {
    val hasIdentity = context.hasIdentity(
      adapter = adapter,
      entity = entity,
      columnName = columnName
    )
    if (hasIdentity) {
      remove(
        nativeValue(
          context.identity(
            adapter = adapter,
            entity = entity,
            columnName = columnName
          )
        )
      )
    }
  }

  private fun deleteWithoutIdentity(): Int {
    val withoutIdentity = ExpressionNode.NullTest(
      operand = ExpressionNode.Field(
        table = unmatchedRows.head.table,
        name = columnName
      ),
      negated = false
    )
    return delete(
      unmatchedRows.copy(
        where = when (val scope = unmatchedRows.where) {
          null -> withoutIdentity
          else -> ExpressionNode.Binary(
            left = scope,
            operator = SqlOperator.AND,
            right = withoutIdentity
          )
        }
      )
    )
  }

  private fun delete(rows: MutationNode<*>) = connection.withStatement(
    label = "STATEMENT",
    renderable = rows
  ) { pooled, statement ->
    pooled.executeDelete(statement)
  }

  private fun delete(identities: ScatterSet<NativeValue>): Int {
    if (identities.isEmpty()) {
      return 0
    }
    return connection.write { pooled ->
      when {
        identities.size <= MAX_BOUND_IDENTITIES -> pooled.delete(identities)
        else -> pooled.deleteThroughTable(identities)
      }
    }
  }

  private fun PooledConnection.delete(identities: ScatterSet<NativeValue>): Int {
    val sql = context.deleteSql(
      columnName = columnName,
      count = identities.size
    )
    return loggingMutation(sql) {
      withStatement(
        sql = sql,
        cache = identities.size == 1
      ) { statement ->
        var index = 1
        identities.forEach { identity ->
          bindNativeValue(
            statement = statement,
            index = index++,
            value = identity
          )
        }
        executeDelete(statement)
      }
    }
  }

  private fun PooledConnection.deleteThroughTable(identities: ScatterSet<NativeValue>): Int {
    execute("CREATE TABLE IF NOT EXISTS $DELETED_IDENTITIES (id)")
    withStatement("INSERT INTO $DELETED_IDENTITIES VALUES (?)") { statement ->
      identities.forEach { identity ->
        bindNativeValue(
          statement = statement,
          index = 1,
          value = identity
        )
        statement.step()
        statement.reset()
      }
    }
    val sql = "DELETE FROM ${adapter.tableSource} WHERE ${quoteSqlIdentifier(columnName)} IN " +
        "(SELECT id FROM $DELETED_IDENTITIES)"
    val deleted = loggingMutation(sql) {
      withStatement(
        sql = sql,
        block = { executeDelete(it) }
      )
    }
    execute("DELETE FROM $DELETED_IDENTITIES")
    return deleted
  }

  private fun PooledConnection.executeDelete(statement: SQLiteStatement): Int {
    val changesBefore = mutations.totalChanges()
    return mutations
      .executeUpdateDelete(statement)
      .also {
        if (mutations.totalChanges() != changesBefore) {
          deletionChangedRows = true
        }
      }
  }

  private fun sendTableTriggers() {
    if (deletionChangedRows) {
      connection.sendTableTrigger(
        table = adapter.tableName,
        effect = TableEffect.DELETE
      )
    }
    writer.changedTables.forEach { table, updated ->
      connection.sendTableTrigger(
        table = table,
        assignedColumns = when {
          updated -> EntityUpdateColumns
          else -> null
        }
      )
    }
  }
}

internal inline fun DbConnectionImpl.withStatement(
  label: String,
  renderable: SqlRenderable,
  block: (PooledConnection, SQLiteStatement) -> Int
): Int {
  val query = prepareQuery(
    renderable = renderable,
    connection = this
  )
  return write { pooled ->
    loggingStatement(
      label = label,
      sql = query.sql,
      rowCount = { it }
    ) {
      pooled.withStatement(query.sql) { statement ->
        bindNativeValues(
          statement = statement,
          values = query.bind(emptyList())
        )
        block(pooled, statement)
      }
    }
  }
}

private class ChangedEntityWriter(val storedRows: StoredRows<*>) {
  val changedTables: ScatterMap<String, Boolean>
    field = MutableScatterMap()

  fun <M> write(
    rows: StoredTableRows<M>,
    position: Int,
    entity: M,
    context: OperationContext
  ): EntityPersistResult? {
    val adapter = rows.adapter
    val columnName = rows.columnName
    adapter
      .recursiveOrNull()
      ?.persistRelationships(
        entity = entity,
        operations = ChangedRelationshipOperations(
          context = context,
          writer = this
        )
      )
    val hasGeneratedIdentity = columnName in context.generatedRelationshipIds
    val hasIdentity = position >= 0 || context.hasIdentity(
      adapter = adapter,
      entity = entity,
      columnName = columnName
    )
    if (!hasIdentity) {
      return insert(
        adapter = adapter,
        entity = entity,
        context = context
      )
    }
    val row = when {
      hasGeneratedIdentity -> StoredRow.UNKNOWN
      else -> rows.storedRow(
        position = position,
        entity = entity,
        hasGeneratedIds = context.generatedRelationshipIds.isNotEmpty()
      )
    }
    val written = when {
      row == StoredRow.EXISTING && rows.updatesConditionally -> updateDiffering(
        rows = rows,
        entity = entity,
        context = context
      )
      else -> write(
        row = when (row) {
          StoredRow.UNKNOWN, StoredRow.EXISTING -> matchStoredRow(
            rows = rows,
            entity = entity,
            context = context
          )
          else -> row
        },
        rows = rows,
        entity = entity,
        context = context
      )
    }
    if (!hasGeneratedIdentity) {
      rows.remember(
        position = position,
        entity = entity,
        written = written,
        hasGeneratedIds = context.generatedRelationshipIds.isNotEmpty()
      )
    }
    return written
  }

  private fun <M> write(
    row: StoredRow,
    rows: StoredTableRows<M>,
    entity: M,
    context: OperationContext
  ) = when (row) {
    StoredRow.SAME -> null
    StoredRow.DIFFERENT -> update(
      rows = rows,
      entity = entity,
      context = context
    )
    else -> insert(
      adapter = rows.adapter,
      entity = entity,
      context = context
    )
  }

  private fun <M> updateDiffering(
    rows: StoredTableRows<M>,
    entity: M,
    context: OperationContext
  ): EntityPersistResult? {
    val updated = context.withStatement(sql = rows.sql::updateDiffering) { statement, pooled ->
      rows.adapter.bindToUpdateStatement(
        statement = statement,
        entity = entity,
        columnName = rows.columnName,
        generatedRelationshipIds = context.generatedRelationshipIds
      )
      pooled.mutations.executeUpdateDelete(statement)
    }
    if (updated == 0) {
      return null
    }
    context.logUpdate(entity = entity)
    changed(
      table = rows.adapter.tableName,
      updated = true
    )
    return EntityPersistResult.Updated
  }

  private fun <M> matchStoredRow(
    rows: StoredTableRows<M>,
    entity: M,
    context: OperationContext
  ): StoredRow {
    val match = context.withQuery(
      sql = {
        when {
          context.ignoreNullValues -> rows.sql.matchIgnoringNulls
          else -> rows.sql.match
        }
      }
    ) { statement ->
      rows.adapter.bindToUpdateStatement(
        statement = statement,
        entity = entity,
        columnName = rows.columnName,
        generatedRelationshipIds = context.generatedRelationshipIds
      )
      statement.queryLong()
    }
    return when (match) {
      SAME_VALUES -> StoredRow.SAME
      NO_STORED_ROW -> StoredRow.MISSING
      else -> StoredRow.DIFFERENT
    }
  }

  private fun <M> update(
    rows: StoredTableRows<M>,
    entity: M,
    context: OperationContext
  ): EntityPersistResult {
    val updated = UpdateExecutors.updateEntity(
      adapter = rows.adapter,
      entity = entity,
      context = context,
      columnName = rows.columnName
    )
    if (!updated) {
      throw OperationFailedException("Failed to update $entity")
    }
    changed(
      table = rows.adapter.tableName,
      updated = true
    )
    return EntityPersistResult.Updated
  }

  private fun <M> insert(
    adapter: EntityIdentityAdapter<M>,
    entity: M,
    context: OperationContext
  ): EntityPersistResult {
    val replaceableId = adapter.replaceableId(entity)
    val rowId = when {
      context.ignoreNullValues -> InsertExecutors.insertNotNullValues(
        adapter = adapter,
        entity = entity,
        context = context
      )
      else -> InsertExecutors.insertEntity(
        adapter = adapter,
        entity = entity,
        context = context
      )
    } ?: throw OperationFailedException("Failed to insert $entity")
    if (replaceableId != null && replaceableId != adapter.replaceableId(entity)) {
      storedRows.forget()
    }
    changed(
      table = adapter.tableName,
      updated = false
    )
    return EntityPersistResult.Inserted(adapter.insertedRowId(rowId))
  }

  private fun <M> EntityIdentityAdapter<M>.replaceableId(entity: M) = when {
    this is EntityGeneratedIdAdapter<*> && this is EntityDefaultIdentityAdapter<M> && hasIdentityValue(
      entity = entity,
      columnName = defaultIdentityColumnName
    ) -> identity(
      entity = entity,
      columnName = defaultIdentityColumnName
    )
    else -> null
  }

  private fun changed(table: String, updated: Boolean) {
    val alreadyUpdated = changedTables[table]
    if (alreadyUpdated == null) {
      storedRows.forgetChangedByWriting(table)
    }
    if (alreadyUpdated != true) {
      changedTables[table] = updated
    }
  }
}

private class ChangedRelationshipOperations(
  private val context: OperationContext,
  private val writer: ChangedEntityWriter
) : EntityRelationshipOperations {
  override fun <M> persist(
    adapter: EntityDefaultIdentityAdapter<M>,
    entity: M,
    generatedIdColumnName: String?
  ): Boolean {
    val rows = writer.storedRows.relatedTo(adapter)
    val position = rows.add(
      entity = entity,
      isComparable = true
    )
    val isUnchanged = adapter.recursiveOrNull() == null && rows.storedRow(
      position = position,
      entity = entity
    ) == StoredRow.SAME
    if (isUnchanged) {
      return true
    }
    val relationshipContext = context.relationshipContext(
      adapter = adapter,
      ignoreNullValues = context.ignoreNullValues
    )
    val written = writer.write(
      rows = rows,
      position = position,
      entity = entity,
      context = relationshipContext
    )
    context.rememberGeneratedId(
      columnName = generatedIdColumnName,
      adapter = adapter,
      relationshipContext = relationshipContext,
      rowId = (written as? EntityPersistResult.Inserted)?.rowId
    )
    return true
  }

  override fun <M> insert(
    adapter: EntityDefaultIdentityAdapter<M>,
    entity: M,
    generatedIdColumnName: String?
  ) = error("Related objects are persisted")

  override fun <M> update(adapter: EntityDefaultIdentityAdapter<M>, entity: M) = error("Related objects are persisted")
}
