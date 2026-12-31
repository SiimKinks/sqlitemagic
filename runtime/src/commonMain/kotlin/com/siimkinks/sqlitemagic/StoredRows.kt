package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.entity.EntityPersistResult
import com.siimkinks.sqlitemagic.exception.OperationFailedException
import com.siimkinks.sqlitemagic.internal.EntityDefaultIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityRelationshipOperations
import com.siimkinks.sqlitemagic.internal.MutableObjectIntMap
import com.siimkinks.sqlitemagic.internal.MutableScatterMap
import com.siimkinks.sqlitemagic.internal.MutableScatterSet
import com.siimkinks.sqlitemagic.internal.ScatterSet
import com.siimkinks.sqlitemagic.internal.SqlUtil.quoteSqlIdentifier
import com.siimkinks.sqlitemagic.internal.recursiveOrNull
import com.siimkinks.sqlitemagic.internal.sql.MutationNode
import com.siimkinks.sqlitemagic.internal.sql.NativeValue
import com.siimkinks.sqlitemagic.internal.sql.SqlRenderable
import com.siimkinks.sqlitemagic.internal.sql.SqlRenderingContext
import com.siimkinks.sqlitemagic.internal.sql.bindNativeValues
import com.siimkinks.sqlitemagic.internal.sql.nativeValue
import kotlin.LazyThreadSafetyMode.NONE

internal const val MAX_BOUND_IDENTITIES = 999

internal enum class StoredRow {
  UNKNOWN,
  MISSING,
  EXISTING,
  DIFFERENT,
  SAME
}

internal class StoredRows<R>(
  private val adapter: EntityIdentityAdapter<R>,
  columnName: String,
  private val entities: Collection<R>,
  private val context: OperationContext
) {
  private val readsRows = context.connection.write { it.copiesRowsIntoWindows }
  private val relatedRows = RelatedRows()
  private val related = MutableScatterMap<String, StoredTableRows<*>>(initialCapacity = 0)
  private val forgottenTables = MutableScatterSet<String>(initialCapacity = 0)
  private val positions = IntArray(entities.size)
  val listed = StoredTableRows(
    adapter = adapter,
    columnName = columnName,
    context = context,
    readsRows = readsRows,
    expectedCount = entities.size
  )

  fun read(scope: MutationNode<*>): MutableScatterSet<NativeValue> {
    entities.forEachIndexed { index, entity ->
      positions[index] = listed.add(
        entity = entity,
        isComparable = !readsRows || relatedRows.add(
          adapter = adapter,
          entity = entity
        )
      )
    }
    if (readsRows) {
      related.forEachValue(StoredTableRows<*>::readListed)
    }
    return listed.readScope(scope)
  }

  fun position(index: Int) = positions[index]

  @Suppress("UNCHECKED_CAST")
  fun <M> relatedTo(adapter: EntityDefaultIdentityAdapter<M>) = related[adapter.tableName] as StoredTableRows<M>?
    ?: StoredTableRows(
      adapter = adapter,
      columnName = adapter.defaultIdentityColumnName,
      context = context,
      readsRows = readsRows,
      expectedCount = entities.size
    )
      .also { rows ->
        related[adapter.tableName] = rows
        when (adapter.tableName) {
          this.adapter.tableName -> {
            listed.forget()
            rows.forget()
          }
          in forgottenTables -> rows.forget()
        }
      }

  fun forget() {
    listed.forget()
    related.forEachValue(StoredTableRows<*>::forget)
  }

  fun forgetChangedByWriting(table: String) = forget(
    context.connection.changedIndirectly(
      table = table,
      effect = TableEffect.WRITE,
      assignedColumns = EntityUpdateColumns
    )
  )

  fun forgetChangedByDeleting() = forget(
    context.connection.changedIndirectly(
      table = adapter.tableName,
      effect = TableEffect.DELETE,
      assignedColumns = null
    )
  )

  private fun forget(tables: ScatterSet<String>?) {
    tables?.forEach { table ->
      forgottenTables.add(table)
      if (table == adapter.tableName) {
        listed.forget()
      }
      related[table]?.forget()
    }
  }

  private inner class RelatedRows : EntityRelationshipOperations {
    private var haveIdentities = true

    fun <M> add(adapter: EntityIdentityAdapter<M>, entity: M): Boolean {
      val recursiveAdapter = adapter.recursiveOrNull() ?: return true
      val others = haveIdentities
      haveIdentities = true
      recursiveAdapter.persistRelationships(
        entity = entity,
        operations = this
      )
      return haveIdentities.also { haveIdentities = others }
    }

    override fun <M> persist(
      adapter: EntityDefaultIdentityAdapter<M>,
      entity: M,
      generatedIdColumnName: String?
    ): Boolean {
      val isComparable = add(
        adapter = adapter,
        entity = entity
      )
      val position = relatedTo(adapter).add(
        entity = entity,
        isComparable = isComparable
      )
      if (position < 0) {
        haveIdentities = false
      }
      return true
    }

    override fun <M> insert(
      adapter: EntityDefaultIdentityAdapter<M>,
      entity: M,
      generatedIdColumnName: String?
    ) = error("Related rows are only read")

    override fun <M> update(adapter: EntityDefaultIdentityAdapter<M>, entity: M) = error("Related rows are only read")
  }
}

internal class StoredTableRows<M>(
  val adapter: EntityIdentityAdapter<M>,
  val columnName: String,
  private val context: OperationContext,
  private val readsRows: Boolean,
  expectedCount: Int
) {
  private val positions = MutableObjectIntMap<NativeValue>(expectedCount)
  private val rows = ArrayList<StoredRow>(expectedCount)
  private val entities = ArrayList<M?>(expectedCount)
  private val recordedRows = ArrayList<RecordedRow?>(0)
  private val matcher = RowMatcher(ignoresNulls = context.ignoreNullValues)
  private var isKnown = true
  val sql = context.connection
    .entitySql(
      moduleName = adapter.moduleName,
      tablePosition = adapter.tablePosition
    )
    .storedRows(
      adapter = adapter,
      columnName = columnName
    )
  private val canUpdateConditionally by lazy(NONE) {
    !context.ignoreNullValues && !context.connection.updateMayBeIgnored(adapter.tableName)
  }
  private var lastRowDiffered = false
  val updatesConditionally get() = lastRowDiffered && canUpdateConditionally

  fun add(entity: M, isComparable: Boolean): Int {
    val identity = identityOf(entity) ?: return -1
    val position = positions.getOrDefault(
      key = identity,
      defaultValue = -1
    )
    if (position >= 0) {
      return position
    }
    positions[identity] = rows.size
    rows += StoredRow.UNKNOWN
    entities += entity.takeIf { isComparable }
    return rows.lastIndex
  }

  fun forget() {
    isKnown = false
  }

  fun readScope(scope: MutationNode<*>): MutableScatterSet<NativeValue> {
    val comparesValues = comparesValues()
    rows.fill(StoredRow.MISSING)
    val unlisted = MutableScatterSet<NativeValue>()
    val query = ScopeQuery(
      columns = columns(comparesValues),
      scope = scope
    )
    context.connection.withStatement(
      label = "QUERY",
      renderable = query
    ) { _, statement ->
      statement.readRows(
        comparesValues = comparesValues,
        onUnlisted = unlisted::add
      )
    }
    if (scope.where != null && isKnown) {
      readMissing(comparesValues)
    }
    return unlisted
  }

  fun readListed() {
    if (comparesValues()) {
      rows.fill(StoredRow.MISSING)
      readMissing(comparesValues = true)
    }
  }

  fun storedRow(
    position: Int,
    entity: M,
    hasGeneratedIds: Boolean = false
  ): StoredRow {
    if (position < 0 || !isKnown) {
      return StoredRow.UNKNOWN
    }
    val row = rows[position]
    if (row != StoredRow.SAME && row != StoredRow.DIFFERENT) {
      return row
    }
    val compared = entities[position]
    return when {
      compared == null || hasGeneratedIds -> StoredRow.EXISTING
      compared === entity -> row
      row == StoredRow.DIFFERENT || context.ignoreNullValues -> StoredRow.EXISTING
      else -> compare(
        entity = entity,
        row = recordedRow(
          position = position,
          entity = compared
        )
      )
    }
  }

  fun remember(
    position: Int,
    entity: M,
    written: EntityPersistResult?,
    hasGeneratedIds: Boolean
  ) {
    lastRowDiffered = written == EntityPersistResult.Updated
    if (position < 0 || !isKnown || written == null && rows[position] == StoredRow.SAME) {
      return
    }
    rows[position] = when {
      hasOtherId(
        entity = entity,
        written = written
      ) -> StoredRow.UNKNOWN
      hasGeneratedIds -> StoredRow.EXISTING
      else -> StoredRow.SAME
    }
    entities[position] = entity
    if (position < recordedRows.size) {
      recordedRows[position] = null
    }
  }

  private fun hasOtherId(entity: M, written: EntityPersistResult?): Boolean {
    val rowId = (written as? EntityPersistResult.Inserted)?.rowId ?: return false
    val identity = identityOf(entity)
    return identity is NativeValue.Integer && identity.value != rowId
  }

  private fun identityOf(entity: M) = when {
    adapter.hasIdentityValue(
      entity = entity,
      columnName = columnName
    ) -> nativeValue(
      adapter.identity(
        entity = entity,
        columnName = columnName
      )
    )
    else -> null
  }

  private fun recordedRow(position: Int, entity: M): RecordedRow {
    while (recordedRows.size <= position) {
      recordedRows += null
    }
    return recordedRows[position] ?: RecordedRow(adapter.maxColumns).also { row ->
      bind(
        statement = row,
        entity = entity
      )
      recordedRows[position] = row
    }
  }

  private fun comparesValues() = isKnown && (sql.columns.isEmpty() || readsRows && !adapter.hasBlobs)

  private fun columns(comparesValues: Boolean) = when {
    comparesValues -> sql.comparedColumns
    else -> sql.identity
  }

  private fun readMissing(comparesValues: Boolean) {
    val missing = arrayListOf<NativeValue>()
    positions.forEach { identity, position ->
      if (rows[position] == StoredRow.MISSING) {
        missing += identity
      }
    }
    missing
      .chunked(MAX_BOUND_IDENTITIES)
      .forEach { identities ->
        readRows(
          identities = identities,
          comparesValues = comparesValues
        )
      }
  }

  private fun readRows(identities: List<NativeValue>, comparesValues: Boolean) {
    val query = buildString {
      append("SELECT ")
      append(columns(comparesValues))
      append(" FROM ")
      append(adapter.tableSource)
      append(" WHERE ")
      append(sql.identity)
      append(" IN (")
      appendPlaceholders(identities.size)
      append(')')
    }
    context.withQuery(
      sql = { query },
      cache = false,
      rowCount = { it }
    ) { statement ->
      bindNativeValues(
        statement = statement,
        values = identities
      )
      statement.readRows(
        comparesValues = comparesValues,
        onUnlisted = {}
      )
    }
  }

  private inline fun SQLiteStatement.readRows(comparesValues: Boolean, onUnlisted: (NativeValue) -> Unit): Int {
    val identityColumn = getColumnCount() - 1
    var count = 0
    while (step()) {
      count++
      val identity = nativeValue(identityColumn)
      val position = positions.getOrDefault(
        key = identity,
        defaultValue = -1
      )
      when {
        position < 0 -> onUnlisted(identity)
        else -> {
          val entity = entities[position]
          rows[position] = when {
            entity == null || !comparesValues -> StoredRow.EXISTING
            else -> compare(
              entity = entity,
              row = this
            )
          }
        }
      }
    }
    return count
  }

  private fun compare(entity: M, row: SQLiteStatement): StoredRow {
    matcher.compareWith(row)
    try {
      bind(
        statement = matcher,
        entity = entity
      )
    } catch (_: OperationFailedException) {
      return StoredRow.EXISTING
    }
    return when {
      matcher.matches -> StoredRow.SAME
      else -> StoredRow.DIFFERENT
    }
  }

  private fun bind(statement: SQLiteStatement, entity: M) = adapter.bindToUpdateStatement(
    statement = statement,
    entity = entity,
    columnName = columnName,
    generatedRelationshipIds = emptyMap()
  )
}

internal class StoredRowSql(
  private val adapter: EntityIdentityAdapter<*>,
  columnName: String
) {
  val columns = adapter.updatedColumns(columnName)
  val identity = quoteSqlIdentifier(columnName)
  val comparedColumns by lazy(NONE) {
    (columns + identity).joinToString()
  }
  val match by lazy(NONE) { matching(columns.joinToString(separator = " AND ") { "$it IS ?" }) }
  val matchIgnoringNulls by lazy(NONE) {
    matching(
      joinColumns(separator = " AND ") { column, parameter -> "($parameter IS NULL OR $column IS $parameter)" }
    )
  }
  val updateDiffering by lazy(NONE) {
    val values = joinColumns(separator = ", ") { column, parameter -> "$column=$parameter" }
    val matches = joinColumns(separator = " AND ") { column, parameter -> "$column IS $parameter" }
    "UPDATE ${adapter.tableSource} SET $values WHERE $identity=?${columns.size + 1} AND NOT ($matches)"
  }

  private fun matching(matches: String) =
    "SELECT IFNULL((SELECT ${matches.ifEmpty { "1" }} FROM ${adapter.tableSource} WHERE $identity=?), -1)"

  private fun joinColumns(separator: String, render: (String, String) -> String) = columns
    .withIndex()
    .joinToString(separator) { (index, column) -> render(column, "?${index + 1}") }
}

private class ScopeQuery(
  private val columns: String,
  private val scope: MutationNode<*>
) : SqlRenderable {
  override fun render(context: SqlRenderingContext) {
    val table = scope.head.table
    context.addSource(table)
    context.sql
      .append("SELECT ")
      .append(columns)
      .append(" FROM ")
    context.appendTarget(table)
    scope.where?.let { where ->
      context.sql.append(" WHERE ")
      where.render(context)
    }
  }
}
