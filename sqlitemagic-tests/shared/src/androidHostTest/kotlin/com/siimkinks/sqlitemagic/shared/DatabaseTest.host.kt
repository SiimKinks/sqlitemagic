package com.siimkinks.sqlitemagic.shared

import android.app.Application
import android.content.pm.ApplicationInfo
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.siimkinks.sqlitemagic.SqliteMagic
import java.io.File
import java.nio.file.Files

internal actual fun databaseIn(
  directory: String
) = SqliteMagic.builder(
  object : Application() {
    override fun getDatabasePath(
      name: String
    ) = File(directory, name)

    override fun getApplicationInfo() = ApplicationInfo()
  }
)

internal actual fun newDirectory(): String = Files
  .createTempDirectory("shared")
  .toString()

internal actual fun newDriver(): SQLiteDriver = BundledSQLiteDriver()
