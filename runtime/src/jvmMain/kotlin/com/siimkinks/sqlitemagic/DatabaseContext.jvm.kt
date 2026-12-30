package com.siimkinks.sqlitemagic

import androidx.annotation.CheckResult
import java.io.File

actual open class DatabaseContext internal constructor(
  internal val directory: File,
  internal val debugMigrations: Boolean
)

/**
 * Create a new database connection configuration builder.
 *
 * @param directory Directory of the database files, which is created when missing
 * @param debugMigrations Whether to run the debug migrations instead of the release migrations. Use another directory
 *     for such a database, because opening it with the release migrations recreates it
 * @return A new database connection configuration builder
 */
@CheckResult
fun SqliteMagic.builder(
  directory: File,
  debugMigrations: Boolean = false
) = builder(
  DatabaseContext(
    directory = directory,
    debugMigrations = debugMigrations
  )
)

internal actual fun DatabaseContext.environment(): DatabaseEnvironment = object : DatabaseEnvironment {
  override val isDebuggable = debugMigrations

  override fun databasePath(name: String): String {
    directory.mkdirs()
    return directory
      .resolve(name)
      .path
  }
}
