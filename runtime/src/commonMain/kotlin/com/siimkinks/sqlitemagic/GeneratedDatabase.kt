package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteConnection
import com.siimkinks.sqlitemagic.internal.GeneratedForeignKey
import com.siimkinks.sqlitemagic.internal.GeneratedView
import com.siimkinks.sqlitemagic.internal.InternalSqliteMagicApi
import com.siimkinks.sqlitemagic.internal.MutableScatterSet

interface GeneratedDatabase {
  @InternalSqliteMagicApi
  val dbName: String?

  @InternalSqliteMagicApi
  val dbVersion: Int

  /** Debug version of a shared database, or null when the application should use [dbVersion]. */
  @InternalSqliteMagicApi
  val debugDbVersion: Int? get() = null

  @InternalSqliteMagicApi
  val submoduleNames: Array<String>?

  @InternalSqliteMagicApi
  val isDebug: Boolean

  @InternalSqliteMagicApi
  fun applySchemaPragmas(connection: SQLiteConnection)

  @InternalSqliteMagicApi
  fun createSchema(connection: SQLiteConnection)

  @InternalSqliteMagicApi
  fun createTemporarySchema(connection: SQLiteConnection) = Unit

  @InternalSqliteMagicApi
  fun clearData(connection: SQLiteConnection): MutableScatterSet<String>

  @InternalSqliteMagicApi
  fun collectForeignKeys(foreignKeys: MutableList<GeneratedForeignKey>) = Unit

  @InternalSqliteMagicApi
  fun collectGeneratedViews(views: MutableList<GeneratedView>) = Unit

  @InternalSqliteMagicApi
  fun migrateViews(connection: SQLiteConnection)

  @InternalSqliteMagicApi
  fun getNrOfTables(moduleName: String?): Int

  /**
   * Read a migration script embedded in this database.
   *
   * @param name Script file name, including the `.sql` extension
   * @param isDebug Whether to read the debug history
   * @return Script lines in execution order, or null when the script is absent
   */
  @InternalSqliteMagicApi
  fun migrationScript(name: String, isDebug: Boolean): List<String>? = null
}
