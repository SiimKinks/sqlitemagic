package com.siimkinks.sqlitemagic.model

import com.siimkinks.sqlitemagic.Environment

internal fun Environment.triggerTableNames(table: TableElement): Set<String> {
  val tableNames = linkedSetOf<String>()

  fun collect(typeKey: String) {
    val current = tableElements[typeKey] ?: return
    if (!tableNames.add(current.tableName)) return
    current.recursiveRelationshipColumns
      .mapNotNull(ColumnElement::referencedTableTypeKey)
      .forEach(::collect)
  }

  collect(table.typeKey)
  return tableNames
}
