package com.siimkinks.sqlitemagic

import androidx.annotation.CheckResult
import com.siimkinks.sqlitemagic.migration.MigrationScripts
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import kotlin.experimental.ExperimentalNativeApi

actual open class DatabaseContext internal constructor(
  internal val directory: String
)

/**
 * Create a new database connection configuration builder.
 *
 * @param directory Directory of the database files, which is created when missing. Defaults to the application's
 *     Application Support directory; pass an app group's directory to share databases with extensions.
 * @return A new database connection configuration builder
 */
@CheckResult
fun SqliteMagic.builder(directory: String = applicationSupportDirectory()) = builder(DatabaseContext(directory))

private fun applicationSupportDirectory() = NSSearchPathForDirectoriesInDomains(
  directory = NSApplicationSupportDirectory,
  domainMask = NSUserDomainMask,
  expandTilde = true
).first() as String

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
