package com.siimkinks.sqlitemagic

import androidx.annotation.CheckResult
import com.siimkinks.sqlitemagic.migration.MigrationScripts
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import kotlin.experimental.ExperimentalNativeApi

actual open class DatabaseContext internal constructor(
  internal val directory: String
)

/**
 * Create a new database connection configuration builder.
 *
 * On iOS, pass an app group's directory to share databases with extensions.
 *
 * A debug binary runs the debug migrations. On macOS, use another directory for its database, because opening it in a
 * release binary recreates it.
 *
 * @param directory Directory of the database files, which is created when missing
 * @return A new database connection configuration builder
 */
@CheckResult
fun SqliteMagic.builder(directory: String) = builder(DatabaseContext(directory))

@OptIn(ExperimentalForeignApi::class)
internal actual fun DatabaseContext.databasePath(name: String): String {
  NSFileManager.defaultManager.createDirectoryAtPath(
    path = directory,
    withIntermediateDirectories = true,
    attributes = null,
    error = null
  )
  return "$directory/$name"
}

internal actual fun DatabaseContext.migrationScripts() = MigrationScripts { null }

@OptIn(ExperimentalNativeApi::class)
internal actual fun DatabaseContext.isDebuggable() = Platform.isDebugBinary
