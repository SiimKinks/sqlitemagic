package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.migration.SchemaForeignKey
import com.siimkinks.sqlitemagic.migration.SchemaForeignKeyAction.CASCADE
import com.siimkinks.sqlitemagic.migration.SchemaForeignKeyAction.NO_ACTION
import com.siimkinks.sqlitemagic.utils.quoteSqlIdentifier

internal fun List<TableStructure>.mutualReferences(): List<Pair<TableStructure, SchemaForeignKey>> {
  val tableNames = mapTo(destination = hashSetOf()) { it.name.normalizedSqlIdentifier() }
  return flatMap { table ->
    table.foreignKeys
      .filter { it.normalizedReferencedTable in tableNames }
      .map(table::to)
  }
}

internal val SchemaForeignKey.blocksClearingOwnTable get() = onDelete != NO_ACTION && onDelete != CASCADE

internal fun List<Pair<TableStructure, SchemaForeignKey>>.clearingSql(
  qualifiedName: (String) -> String
): List<String> {
  val nullReferences = this
    .mapNotNull { (table, foreignKey) -> table.nullableColumn(foreignKey)?.let { table.name to it.name } }
    .distinct()
    .groupBy(
      keySelector = { (tableName, _) -> tableName },
      valueTransform = { (_, columnName) -> quoteSqlIdentifier(columnName) }
    )
    .map { (tableName, columns) ->
      "UPDATE ${qualifiedName(tableName)} SET " +
          columns.joinToString { "$it = NULL" } +
          " WHERE ${columns.joinToString(separator = " OR ") { "$it IS NOT NULL" }}"
    }
  val ownRowReferences = this
    .filter { (table, foreignKey) ->
      table.nullableColumn(foreignKey) == null &&
          foreignKey.blocksClearingOwnTable &&
          foreignKey.normalizedReferencedTable == table.name.normalizedSqlIdentifier()
    }
    .map { (table, foreignKey) ->
      val columns = foreignKey.columns
        .map(::quoteSqlIdentifier)
        .zip(foreignKey.referencedColumns.map(::quoteSqlIdentifier))
      "UPDATE ${qualifiedName(table.name)} SET " +
          columns.joinToString { (column, key) -> "$column = $key" } +
          " WHERE ${columns.joinToString(separator = " OR ") { (column, key) -> "$column <> $key" }}"
    }
  return nullReferences + ownRowReferences
}

internal fun TableStructure.requiredReferences(
  predicate: (SchemaForeignKey) -> Boolean = { true }
) = foreignKeys
  .filter { nullableColumn(it) == null && predicate(it) }
  .mapTo(
    destination = linkedSetOf(),
    transform = SchemaForeignKey::normalizedReferencedTable
  )

internal fun List<String>.normalizedNames() = map(String::normalizedSqlIdentifier)

private fun TableStructure.nullableColumn(foreignKey: SchemaForeignKey): ColumnStructure? {
  val columnNames = foreignKey.columns.normalizedNames()
  return columns.firstOrNull { it.lookupName in columnNames && !it.notNull && !it.id && !it.rowId }
}
