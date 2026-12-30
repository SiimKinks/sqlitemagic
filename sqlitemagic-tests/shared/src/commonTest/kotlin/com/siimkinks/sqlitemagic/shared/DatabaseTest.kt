package com.siimkinks.sqlitemagic.shared

import androidx.sqlite.SQLiteDriver
import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.SqliteMagic.DatabaseSetupBuilder
import com.siimkinks.sqlitemagic.SqliteMagicDatabase
import kotlin.test.AfterTest

internal expect fun databaseIn(
  directory: String
): DatabaseSetupBuilder

internal expect fun newDirectory(): String

internal expect fun newDriver(): SQLiteDriver

internal abstract class DatabaseTest {
  protected val directory = newDirectory()
  protected val driver = newDriver()

  init {
    open { this }
  }

  @AfterTest
  fun close() = SqliteMagic
    .getDefaultConnection()
    .close()

  protected fun open(
    configure: DatabaseSetupBuilder.() -> DatabaseSetupBuilder
  ) = builder()
    .configure()
    .openDefaultConnection()

  protected fun builder() = databaseIn(directory)
    .database(SqliteMagicDatabase())
    .driver(driver)
}
