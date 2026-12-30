package com.siimkinks.sqlitemagic.manager

import java.io.File
import java.util.Locale

internal fun stageStructure(
  directory: File,
  database: GeneratedDatabaseElement,
  structure: DatabaseStructure
) {
  clearStagedStructure(directory)
  DatabaseStructureJson.write(
    file = directory.resolve(
      database
        .submoduleName
        ?.let(::submoduleStructureFileName)
        ?: "latest.struct"
    ),
    structure = structure
  )
  if (!database.isSubmodule) {
    directory
      .resolve("latest.version")
      .writeText(database.databaseVersion.toString())
  }
}

internal fun clearStagedStructure(directory: File) = directory
  .listFiles { it.extension == "struct" || it.name == "latest.version" }
  .orEmpty()
  .forEach(File::delete)

internal fun submoduleStructureFileName(name: String) = "latest_${name.lowercase(Locale.ROOT)}.struct"
