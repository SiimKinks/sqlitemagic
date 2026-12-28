package com.siimkinks.sqlitemagic.foreignkey

import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.NO_ACTION
import com.siimkinks.sqlitemagic.element.TypeKey
import com.siimkinks.sqlitemagic.model.TableElement
import com.siimkinks.sqlitemagic.utils.quoteSqlIdentifier

internal data class ForeignKeySeed(
  val references: KSClassDeclaration?,
  val columns: List<String>,
  val referencedColumns: List<String>,
  val onDelete: ForeignKeyAction,
  val onUpdate: ForeignKeyAction,
  val isDeferred: Boolean
)

internal data class ForeignKeyElement(
  val columnNames: List<String>,
  val referencedTableTypeKey: TypeKey,
  val referencedTableName: String,
  val referencedColumnNames: List<String>,
  val onDelete: ForeignKeyAction,
  val onUpdate: ForeignKeyAction,
  val isDeferred: Boolean
) {
  fun referencesSql() = buildString {
    append("REFERENCES ")
    append(quoteSqlIdentifier(referencedTableName))
    append(referencedColumnNames.quotedColumnList())
    if (onDelete != NO_ACTION) {
      append(" ON DELETE ")
      append(onDelete.sql)
    }
    if (onUpdate != NO_ACTION) {
      append(" ON UPDATE ")
      append(onUpdate.sql)
    }
    if (isDeferred) {
      append(" DEFERRABLE INITIALLY DEFERRED")
    }
  }

  fun tableConstraintSql() = "FOREIGN KEY ${columnNames.quotedColumnList()} ${referencesSql()}"

  fun isKeySetByEntityUpdates(referencedTable: TableElement) = referencedTable.allColumns.any { column ->
    column.isSetByUpdate && column.columnName in referencedColumnNames
  }
}

private val ForeignKeyAction.sql get() = name.replace(oldChar = '_', newChar = ' ')

private fun List<String>.quotedColumnList() = joinToString(
  separator = ", ",
  prefix = "(",
  postfix = ")",
  transform = ::quoteSqlIdentifier
)
