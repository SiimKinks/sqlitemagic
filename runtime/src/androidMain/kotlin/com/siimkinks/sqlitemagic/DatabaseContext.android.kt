package com.siimkinks.sqlitemagic

import android.app.Application
import android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE
import com.siimkinks.sqlitemagic.SqliteMagic.DatabaseSetupBuilder
import com.siimkinks.sqlitemagic.internal.InternalSqliteMagicApi
import com.siimkinks.sqlitemagic.internal.PlatformLog
import com.siimkinks.sqlitemagic.migration.MigrationResources
import com.siimkinks.sqlitemagic.migration.asScripts
import java.io.File

actual typealias DatabaseContext = Application

@InternalSqliteMagicApi
fun SqliteMagic.unitTestBuilder(directory: File): DatabaseSetupBuilder {
  PlatformLog.usesConsole = true
  return DatabaseSetupBuilder(
    object : DatabaseEnvironment {
      override val isDebuggable = false

      override fun databasePath(name: String): String = directory
        .resolve(name)
        .path
    }
  )
}

internal actual fun DatabaseContext.environment(): DatabaseEnvironment = object : DatabaseEnvironment {
  override val isDebuggable get() = applicationInfo.flags and FLAG_DEBUGGABLE != 0

  override fun databasePath(name: String): String = getDatabasePath(name).path

  override fun migrationScripts() = MigrationResources { assets.open(it.name) }.asScripts()
}
