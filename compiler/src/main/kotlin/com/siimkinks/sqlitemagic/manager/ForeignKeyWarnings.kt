package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.foreignkey.ForeignKeyElement
import com.siimkinks.sqlitemagic.index.IndexColumnElement
import com.siimkinks.sqlitemagic.index.IndexElement
import com.siimkinks.sqlitemagic.model.TableElement

internal fun GeneratedDatabaseElement.foreignKeyWarnings(): List<String> {
  val tablesByType = tables.associateBy(TableElement::typeKey)
  val indexesByTableType = indices.groupBy(IndexElement::tableTypeKey)
  return tables.flatMap { table ->
    table.foreignKeys.flatMap { foreignKey ->
      val referencedTable = tablesByType.getValue(foreignKey.referencedTableTypeKey)
      listOfNotNull(
        foreignKey
          .takeUnless {
            table.hasIndexOn(
              columnNames = it.columnNames,
              indexes = indexesByTableType[table.typeKey].orEmpty()
            )
          }
          ?.unindexedWarning(
            table = table,
            referencedTable = referencedTable
          ),
        foreignKey
          .takeUnless {
            referencedTable.hasKey(
              columnNames = it.referencedColumnNames,
              indexes = indexesByTableType[referencedTable.typeKey].orEmpty()
            )
          }
          ?.missingKeyWarning(
            table = table,
            referencedTable = referencedTable
          )
      )
    }
  }
}

private fun ForeignKeyElement.unindexedWarning(
  table: TableElement,
  referencedTable: TableElement
): String {
  val source = sourceIn(table)
  val lookups = when {
    isKeySetByEntityUpdates(referencedTable) ->
      """every row deleted from "$referencedTableName", and every entity update of one,"""
    else -> """every row deleted from "$referencedTableName""""
  }
  val fix = when (columnNames.size) {
    1 -> "Add @Index to $source"
    else -> "Add an @Index that starts with these columns"
  }
  return """@ForeignKey of $source has no index, so $lookups reads the whole "${table.tableName}" table. $fix"""
}

private fun ForeignKeyElement.missingKeyWarning(
  table: TableElement,
  referencedTable: TableElement
): String {
  val columns = referencedColumnNames.joinToString()
  val fix = when (columnNames.size) {
    1 -> "Add @Unique to ${referencedTable.propertyOf(columns)}"
    else -> "Add a unique @Index of exactly these columns to ${referencedTable.modelName}"
  }
  return "@ForeignKey of ${sourceIn(table)} references ${referencedTable.modelName} ($columns), which is not unique, " +
      """so writes fail with "foreign key mismatch". $fix"""
}

private fun ForeignKeyElement.sourceIn(table: TableElement) = when (columnNames.size) {
  1 -> table.propertyOf(columnNames.single())
  else -> "${table.modelName} (${columnNames.joinToString()})"
}

private fun TableElement.propertyOf(columnName: String) =
  "$modelName.${allColumns.first { it.columnName == columnName }.access.path.displayName}"

private fun TableElement.hasIndexOn(
  columnNames: List<String>,
  indexes: List<IndexElement>
) = hasUniqueColumn(columnNames) || indexes.any { index ->
  index.columnNames.take(columnNames.size).toSet() == columnNames.toSet()
}

private fun TableElement.hasKey(
  columnNames: List<String>,
  indexes: List<IndexElement>
) = hasUniqueColumn(columnNames) || indexes.any { index ->
  index.isUnique && index.columnNames.toSet() == columnNames.toSet()
}

private fun TableElement.hasUniqueColumn(columnNames: List<String>) = allColumns.any { column ->
  column.columnName == columnNames.singleOrNull() && (column.isUnique || column.isId || column.isRowId)
}

private val IndexElement.columnNames get() = columns.map(IndexColumnElement::columnName)
