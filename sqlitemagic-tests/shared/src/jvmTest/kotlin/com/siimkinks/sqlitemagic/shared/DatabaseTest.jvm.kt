package com.siimkinks.sqlitemagic.shared

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.builder
import java.io.File
import java.nio.file.Files

internal actual fun databaseIn(
  directory: String
) = SqliteMagic.builder(File(directory))

internal actual fun newDirectory(): String = Files
  .createTempDirectory("shared")
  .toString()

internal actual fun newDriver(): SQLiteDriver = BundledSQLiteDriver()
