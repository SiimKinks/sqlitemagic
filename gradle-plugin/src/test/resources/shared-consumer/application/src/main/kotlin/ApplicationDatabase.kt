package com.siimkinks.shared.application

import com.siimkinks.shared.catalog.CatalogDatabase
import com.siimkinks.sqlitemagic.annotation.Database
import com.siimkinks.sqlitemagic.annotation.Id
import com.siimkinks.sqlitemagic.annotation.Table

@Database(
  name = "application.db",
  version = 1,
  submodules = [CatalogDatabase::class]
)
object ApplicationDatabase

@Table
data class Cart(
  @Id val id: Long?,
  val name: String
)
