package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.internal.EntityDefaultIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityRecursiveAdapter
import com.siimkinks.sqlitemagic.internal.EntityRelationshipOperations
import com.siimkinks.sqlitemagic.internal.MutableScatterMap
import com.siimkinks.sqlitemagic.internal.SqlUtil.quoteSqlIdentifier
import com.siimkinks.sqlitemagic.internal.sql.bindNativeValue
import com.siimkinks.sqlitemagic.internal.sql.nativeValue

internal class StoredColumn<M>(
  val name: String,
  val read: (M) -> Any?
)

internal infix fun <M> String.readBy(read: (M) -> Any?) = StoredColumn(
  name = this,
  read = read
)

internal open class StoredAdapter<M>(
  final override val tableName: String,
  override val tablePosition: Int,
  private val columns: List<StoredColumn<M>>,
  generatesId: Boolean = false,
  override val hasBlobs: Boolean = false
) : EntityDefaultIdentityAdapter<M> {
  private val insertedColumns = when {
    generatesId -> columns.drop(1)
    else -> columns
  }

  override val moduleName: String? = null
  override val withoutRowId = false
  override val tableSource = "main.${quoteSqlIdentifier(tableName)}"
  override val insertSql = "INSERT%s INTO $tableSource (${insertedColumns.joinToString { it.name }}) " +
      "VALUES (${insertedColumns.joinToString { "?" }})"
  override val maxColumns = columns.size
  override val defaultIdentityColumnName = columns[0].name

  override fun identity(entity: M, columnName: String) = checkNotNull(columnNamed(columnName).read(entity))

  override fun hasIdentityValue(entity: M, columnName: String) = columnNamed(columnName).read(entity) != null

  override fun updateStatementSql(columnName: String) =
    "UPDATE%s $tableSource SET ${updatedBy(columnName).joinToString { "${it.name}=?" }} WHERE $columnName=?"

  override fun updatedColumns(columnName: String) = updatedBy(columnName)
    .map { it.name }
    .toTypedArray()

  override fun bindToInsertStatement(
    statement: SQLiteStatement,
    entity: M,
    generatedRelationshipIds: Map<String, Long>
  ) = statement.bind(
    columns = insertedColumns,
    entity = entity,
    generatedRelationshipIds = generatedRelationshipIds
  )

  override fun bindToUpdateStatement(
    statement: SQLiteStatement,
    entity: M,
    columnName: String,
    generatedRelationshipIds: Map<String, Long>
  ) = statement.bind(
    columns = updatedBy(columnName) + columnNamed(columnName),
    entity = entity,
    generatedRelationshipIds = generatedRelationshipIds
  )

  override fun bindNotNullForInsert(
    entity: M,
    values: MutableScatterMap<String, Any>,
    generatedRelationshipIds: Map<String, Long>
  ) = values.putNotNull(
    columns = insertedColumns,
    entity = entity
  )

  override fun bindNotNullForUpdate(
    entity: M,
    values: MutableScatterMap<String, Any>,
    columnName: String,
    generatedRelationshipIds: Map<String, Long>
  ) = values.putNotNull(
    columns = updatedBy(columnName),
    entity = entity
  )

  private fun columnNamed(name: String) = columns.first { it.name == name }

  private fun updatedBy(columnName: String) = columns
    .drop(1)
    .filter { it.name != columnName }

  private fun SQLiteStatement.bind(
    columns: List<StoredColumn<M>>,
    entity: M,
    generatedRelationshipIds: Map<String, Long>
  ) = columns.forEachIndexed { index, column ->
    when (val value = generatedRelationshipIds[column.name] ?: column.read(entity)) {
      is Double -> bindDouble(index + 1, value)
      else -> bindNativeValue(
        statement = this,
        index = index + 1,
        value = nativeValue(value)
      )
    }
  }

  private fun MutableScatterMap<String, Any>.putNotNull(columns: List<StoredColumn<M>>, entity: M) {
    clear()
    columns.forEach { column ->
      column
        .read(entity)
        ?.let { this[column.name] = it }
    }
  }
}

internal class RelatedAdapter<M, R>(
  tableName: String,
  tablePosition: Int,
  columns: List<StoredColumn<M>>,
  override val triggerTableNames: Array<String>,
  private val relatedAdapter: EntityDefaultIdentityAdapter<R>,
  private val generatedIdColumnName: String? = null,
  private val related: (M) -> R?
) : StoredAdapter<M>(
  tableName = tableName,
  tablePosition = tablePosition,
  columns = columns
), EntityRecursiveAdapter<M> {
  override fun insertRelationships(entity: M, operations: EntityRelationshipOperations) = error("Not inserted")

  override fun updateRelationships(entity: M, operations: EntityRelationshipOperations) = error("Not updated")

  override fun persistRelationships(entity: M, operations: EntityRelationshipOperations) = related(entity)
    ?.let {
      operations.persist(
        adapter = relatedAdapter,
        entity = it,
        generatedIdColumnName = generatedIdColumnName
      )
    }
    ?: true
}
