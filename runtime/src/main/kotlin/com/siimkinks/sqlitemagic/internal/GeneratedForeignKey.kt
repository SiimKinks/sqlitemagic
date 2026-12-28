package com.siimkinks.sqlitemagic.internal

import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.NO_ACTION

@InternalSqliteMagicApi
class GeneratedForeignKey(
  val table: String,
  val columns: Array<String>,
  val referencedTable: String,
  val referencedColumns: Array<String>,
  val onDelete: ForeignKeyAction = NO_ACTION,
  val onUpdate: ForeignKeyAction = NO_ACTION,
  val isKeySetByEntityUpdates: Boolean = false
)
