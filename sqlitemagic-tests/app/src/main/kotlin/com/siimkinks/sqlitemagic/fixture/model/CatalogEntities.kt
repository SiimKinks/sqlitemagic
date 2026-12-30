package com.siimkinks.sqlitemagic.fixture.model

import com.siimkinks.sqlitemagic.annotation.ForeignKey
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.CASCADE
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.RESTRICT
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.SET_NULL
import com.siimkinks.sqlitemagic.annotation.Id
import com.siimkinks.sqlitemagic.annotation.Index
import com.siimkinks.sqlitemagic.annotation.Table
import com.siimkinks.sqlitemagic.annotation.Unique

@Table
data class CatalogCategory(
  @Id(autoIncrement = false)
  val id: Long,
  @Unique
  val slug: String,
  @Index
  @ForeignKey(CatalogCategory::class, onDelete = RESTRICT)
  val parentId: Long? = null
)

@Table
data class CatalogProduct(
  @Id(autoIncrement = false)
  val id: Long,
  @Index
  @ForeignKey(CatalogCategory::class, onDelete = SET_NULL)
  val categoryId: Long?,
  @Index
  @ForeignKey(
    CatalogCategory::class,
    referencedColumns = ["slug"],
    onUpdate = CASCADE,
    deferred = true
  )
  val shelfSlug: String
)
