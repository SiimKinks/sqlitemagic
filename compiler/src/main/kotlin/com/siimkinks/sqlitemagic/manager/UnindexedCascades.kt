package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.model.ColumnElement
import com.siimkinks.sqlitemagic.model.TableElement

internal fun GeneratedDatabaseElement.unindexedCascadeWarnings() = tables.flatMap { table ->
  table
    .relationshipColumns
    .filter { column ->
      column.relationship?.onDeleteCascade == true && !isIndexed(
        table = table,
        column = column
      )
    }
    .map { column ->
      val property = "${table.modelName}.${column.access.path.displayName}"
      val parentTable = checkNotNull(column.relationship).referencedTableName
      """$property uses onDeleteCascade without an index, so every row deleted from "$parentTable" reads the """ +
          """whole "${table.tableName}" table. Add @Index to $property"""
    }
}

private fun GeneratedDatabaseElement.isIndexed(table: TableElement, column: ColumnElement) =
  column.isUnique || column.isId || indices.any { index ->
    index.tableTypeKey == table.typeKey && index.columns.first().columnName == column.columnName
  }
