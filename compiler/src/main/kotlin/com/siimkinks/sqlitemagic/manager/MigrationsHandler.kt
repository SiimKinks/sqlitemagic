package com.siimkinks.sqlitemagic.manager

import java.io.File

internal class MigrationsHandler(
  private val currentStructure: DatabaseStructure,
  private val previousStructure: DatabaseStructure?,
  private val outputStructureFile: File,
  private val migrationOutputFile: File,
  private val transaction: FileSnapshotTransaction,
  private val warn: (String) -> Unit = {}
) {
  fun migrate(): Boolean {
    val migration = previousStructure?.let { previous ->
      planSchemaMigration(
        previous = previous,
        current = currentStructure
      )
    }
    transaction.writeTextIfChanged(
      file = outputStructureFile,
      text = DatabaseStructureJson.write(currentStructure)
    )
    val statements = migration?.statements.orEmpty()
    when {
      statements.isNotEmpty() -> transaction.writeTextIfChanged(
        file = migrationOutputFile,
        text = migrationScript(statements)
      )
      migrationOutputFile.isFile -> transaction.delete(migrationOutputFile)
    }
    migration?.warnings?.forEach(warn)
    return migration?.diff?.hasPersistentChanges == true
  }
}

internal fun migrationScript(lines: List<String>) = lines.joinToString(
  separator = "\n",
  postfix = "\n"
)
