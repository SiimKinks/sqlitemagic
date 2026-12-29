package com.siimkinks.shared.catalog

import com.siimkinks.sqlitemagic.annotation.Id
import com.siimkinks.sqlitemagic.annotation.SubmoduleDatabase
import com.siimkinks.sqlitemagic.annotation.Table

@SubmoduleDatabase("Catalog")
object CatalogDatabase

@Table
data class Product(
  @Id val id: Long?,
  val name: String
)
