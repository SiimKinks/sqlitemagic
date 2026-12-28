package com.siimkinks.sqlitemagic.fixture.model

import com.siimkinks.sqlitemagic.annotation.ForeignKey
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.CASCADE
import com.siimkinks.sqlitemagic.annotation.Id
import com.siimkinks.sqlitemagic.annotation.Table

@Table
data class RowIdChild(
  @Id val id: Long? = null,
  @ForeignKey(onDelete = CASCADE) val parent: RowIdEntity,
  val label: String
)
