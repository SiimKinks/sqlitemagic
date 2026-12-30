package com.siimkinks.sqlitemagic.manager

import java.io.File

private const val INITIAL_DEBUG_DATABASE_VERSION = 1000
private const val DEBUG_MIGRATION_HISTORY_LIMIT = 10

/**
 * Debug version of a database and the scripts that migrate to it.
 *
 * @property version Current debug version
 * @property scripts Retained migration scripts, named after the version they migrate to
 */
class DebugMigrationHistory(
  val version: Int,
  val scripts: List<File>
)

object DebugMigrationCoordinator {
  /**
   * Generate the migration from the previously built schema of [variantName] and update its history.
   *
   * @param databaseDirectory The module's `db` directory, which keeps the history of each variant in `debug`
   * @param variantName Variant whose history to update
   * @param currentStructureFile Current schema, including the submodules
   * @param warn Receives the migration's warnings, or the reason why it failed
   * @return The updated history, or null when the migration failed and the history was left unchanged
   */
  fun migrate(
    databaseDirectory: File,
    variantName: String,
    currentStructureFile: File,
    warn: (String) -> Unit
  ): DebugMigrationHistory? {
    val transaction = FileSnapshotTransaction()
    return try {
      migrate(
        databaseDirectory = databaseDirectory,
        variantName = variantName,
        currentStructure = DatabaseStructureJson.read(currentStructureFile.readText()),
        transaction = transaction,
        warn = warn
      )
    } catch (exception: Exception) {
      transaction.restore(exception)
      warn("Failed to automatically migrate database: ${exception.message}")
      null
    }
  }

  private fun migrate(
    databaseDirectory: File,
    variantName: String,
    currentStructure: DatabaseStructure,
    transaction: FileSnapshotTransaction,
    warn: (String) -> Unit
  ): DebugMigrationHistory {
    val historyDirectory = databaseDirectory.resolve("debug/$variantName")
    val structureFile = historyDirectory.resolve("latest.struct")
    val versionFile = historyDirectory.resolve("latest.version")
    val latestVersion = listOf(versionFile, databaseDirectory.resolve("latest_$variantName.version"))
      .firstOrNull(File::isFile)
      ?.readText()
      ?.toInt()
      ?: INITIAL_DEBUG_DATABASE_VERSION
    val nextVersion = latestVersion + 1
    val migrationHappened = MigrationsHandler(
      currentStructure = currentStructure,
      previousStructure = DatabaseStructureJson.read(structureFile) ?: formerBaseline(databaseDirectory),
      outputStructureFile = structureFile,
      migrationOutputFile = historyDirectory.resolve("$nextVersion.sql"),
      transaction = transaction,
      warn = warn
    ).migrate()
    val version = when {
      migrationHappened -> nextVersion
      else -> latestVersion
    }
    transaction.writeTextIfChanged(
      file = versionFile,
      text = version.toString()
    )
    val (scripts, expiredScripts) = historyDirectory
      .listFiles()
      .orEmpty()
      .filter { it.extension == "sql" }
      .sortedBy(::scriptVersion)
      .partition { scriptVersion(it) > version - DEBUG_MIGRATION_HISTORY_LIMIT }
    expiredScripts.forEach(File::delete)
    return DebugMigrationHistory(
      version = version,
      scripts = scripts
    )
  }
}

private fun scriptVersion(file: File) = file.nameWithoutExtension.toInt()

private fun formerBaseline(databaseDirectory: File): DatabaseStructure? {
  val main = DatabaseStructureJson.read(databaseDirectory.resolve("latest.struct")) ?: return null
  val submodules = databaseDirectory
    .listFiles { it.name.startsWith("latest_") && it.extension == "struct" }
    .orEmpty()
    .sortedBy(File::getName)
    .mapNotNull(DatabaseStructureJson::read)
  return aggregateStructures(listOf(main) + submodules)
}
