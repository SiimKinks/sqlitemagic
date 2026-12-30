package com.siimkinks.sqlitemagic.sample.data

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.SqliteMagicDatabase
import com.siimkinks.sqlitemagic.annotation.Database

@Database(
  name = "todo.db",
  version = 6
)
internal object TodoDatabase

internal fun openTodoDatabase(
  builder: SqliteMagic.DatabaseSetupBuilder
) = builder
  .database(SqliteMagicDatabase())
  .driver(BundledSQLiteDriver())
  .openDefaultConnection()
