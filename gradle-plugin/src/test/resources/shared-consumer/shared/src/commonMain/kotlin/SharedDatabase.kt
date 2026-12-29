package com.siimkinks.shared.database

import com.siimkinks.shared.feature.FeatureDatabase
import com.siimkinks.sqlitemagic.annotation.Database
import com.siimkinks.sqlitemagic.annotation.Id
import com.siimkinks.sqlitemagic.annotation.Table

@Database(
  name = "shared.db",
  version = 1,
  submodules = [FeatureDatabase::class]
)
object SharedDatabase

@Table
data class Note(
  @Id val id: Long?,
  val title: String
)
