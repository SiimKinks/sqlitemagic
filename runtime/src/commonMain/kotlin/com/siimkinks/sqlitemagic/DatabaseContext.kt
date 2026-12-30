package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.migration.MigrationScripts

/** What a platform needs to locate databases: the `Application` on Android, the database directory elsewhere. */
expect open class DatabaseContext

internal expect fun DatabaseContext.environment(): DatabaseEnvironment

internal interface DatabaseEnvironment {
  val isDebuggable: Boolean

  fun databasePath(name: String): String

  fun migrationScripts() = MigrationScripts { null }
}
