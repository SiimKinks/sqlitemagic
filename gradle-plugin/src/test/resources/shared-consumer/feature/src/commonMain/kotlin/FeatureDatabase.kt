package com.siimkinks.shared.feature

import com.siimkinks.sqlitemagic.annotation.Id
import com.siimkinks.sqlitemagic.annotation.SubmoduleDatabase
import com.siimkinks.sqlitemagic.annotation.Table

@SubmoduleDatabase("Feature")
object FeatureDatabase

@Table
data class Tag(
  @Id val id: Long?,
  val name: String
)
