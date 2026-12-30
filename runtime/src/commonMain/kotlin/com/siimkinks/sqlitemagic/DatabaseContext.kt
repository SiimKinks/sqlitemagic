package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.migration.MigrationScripts

/** What a platform needs to locate databases: the `Application` on Android, the database directory elsewhere. */
expect open class DatabaseContext

internal expect fun DatabaseContext.databasePath(name: String): String

internal expect fun DatabaseContext.migrationScripts(): MigrationScripts

internal expect fun DatabaseContext.isDebuggable(): Boolean
