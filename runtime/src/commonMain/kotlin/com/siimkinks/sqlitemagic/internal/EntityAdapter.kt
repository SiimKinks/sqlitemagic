package com.siimkinks.sqlitemagic.internal

import com.siimkinks.sqlitemagic.Unique
import com.siimkinks.sqlitemagic.UniqueColumn

internal fun EntityAdapterMetadata.identityColumnName(column: Unique<*>) = when (column) {
  is UniqueColumn<*, *, *, *, *, *, *> -> {
    require(column.table.name == tableName) { "Column does not identify an entity property" }
    column.name
  }
}

internal fun <M> EntityAdapter<M>.recursiveOrNull() = this as? EntityRecursiveAdapter<M>

internal fun EntityAdapterMetadata.insertedRowId(rowId: Long) = when {
  withoutRowId -> null
  else -> rowId
}

@InternalSqliteMagicApi
interface EntityAdapterMetadata {
  val moduleName: String?
  val tableName: String
  val tableSource: String
  val insertSql: String
  val tablePosition: Int
  val withoutRowId: Boolean
  val maxColumns: Int
}

@InternalSqliteMagicApi
interface EntityRecursiveAdapter<M> : EntityAdapter<M> {
  val triggerTableNames: Array<String>

  fun insertRelationships(
    entity: M,
    operations: EntityRelationshipOperations
  ): Boolean

  fun updateRelationships(
    entity: M,
    operations: EntityRelationshipOperations
  ): Boolean

  fun persistRelationships(
    entity: M,
    operations: EntityRelationshipOperations
  ): Boolean
}

@InternalSqliteMagicApi
interface EntityRelationshipOperations {
  fun <M> insert(
    adapter: EntityDefaultIdentityAdapter<M>,
    entity: M,
    generatedIdColumnName: String? = null
  ): Boolean

  fun <M> update(
    adapter: EntityDefaultIdentityAdapter<M>,
    entity: M
  ): Boolean

  fun <M> persist(
    adapter: EntityDefaultIdentityAdapter<M>,
    entity: M,
    generatedIdColumnName: String? = null
  ): Boolean
}

@InternalSqliteMagicApi
interface EntityAdapter<M> : EntityAdapterMetadata, EntityStatementBinder<M>

@InternalSqliteMagicApi
interface EntityIdentityAdapter<M> : EntityAdapter<M>, EntityIdentityStatementBinder<M> {
  /** The stored value of the identity column [columnName], as the statement binders bind it. */
  fun identity(
    entity: M,
    columnName: String
  ): Any

  fun hasIdentityValue(
    entity: M,
    columnName: String
  ): Boolean

  fun updateStatementSql(columnName: String): String

  /** The quoted columns that `updateStatementSql` sets, in the order in which `bindToUpdateStatement` binds them. */
  fun updatedColumns(columnName: String): Array<String>

  /** Whether rows can hold BLOB values of any size, which SQLite compares without copying them. */
  val hasBlobs: Boolean get() = false
}

@InternalSqliteMagicApi
interface EntityDefaultIdentityAdapter<M> : EntityIdentityAdapter<M> {
  val defaultIdentityColumnName: String
}

@InternalSqliteMagicApi
interface EntityGeneratedIdAdapter<M> : EntityAdapter<M> {
  fun assignGeneratedId(
    entity: M,
    rowId: Long
  )
}
