package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.Environment
import com.siimkinks.sqlitemagic.dbconfig.SubmoduleDatabaseMetadata
import java.io.File

internal fun configuredStructure(
  environment: Environment,
  database: GeneratedDatabaseElement,
  currentStructure: DatabaseStructure
): DatabaseStructure? {
  val isStaged = environment.options.structureOutputDirectory != null
  if (database.submodules.isEmpty() || !isStaged) return currentStructure
  val stagedDirectories = environment.options.structureInputDirectories.map(::File)
  val structures = buildList {
    add("main" to currentStructure)
    database.submodules
      .sortedBy(SubmoduleDatabaseMetadata::moduleName)
      .forEach { submodule ->
        val fileName = submoduleStructureFileName(submodule.moduleName)
        val stagedFiles = stagedDirectories
          .map { it.resolve(fileName) }
          .filter(File::isFile)
        when {
          stagedFiles.isEmpty() -> {
            environment.logger.error(
              "Missing staged current structure snapshot for configured submodule " +
                  "'${submodule.moduleName}' in variant '${environment.options.variantName.orEmpty()}'. Apply the " +
                  "SqliteMagic plugin in the module that declares it and add that module to this module's " +
                  "dependencies. Searched directories: ${stagedDirectories.joinToString { it.absolutePath }}"
            )
            return null
          }
          stagedFiles.size > 1 -> {
            environment.logger.error(
              "Multiple staged current structure snapshots for configured submodule " +
                  "'${submodule.moduleName}': ${stagedFiles.joinToString { it.absolutePath }}"
            )
            return null
          }
        }
        val file = stagedFiles.single()
        val structure = runCatching {
          DatabaseStructureJson.read(file.readText())
        }.getOrElse { exception ->
          environment.logger.error(
            "Malformed current structure snapshot for configured submodule " +
                "'${submodule.moduleName}': ${exception.message.orEmpty()}"
          )
          return null
        }
        add(submodule.moduleName to structure)
      }
  }
  val conflicts = findSchemaIdentityConflicts(structures)
  conflicts.forEach { conflict ->
    environment.logger.error(conflict.run {
      "Duplicate SQLite schema identifier '$name' in ${schema.qualifier} namespace: " +
          "${objectKind.label} '$name' from $source conflicts with " +
          "${previousOwner.objectKind.label} '${previousOwner.name}' from ${previousOwner.source}"
    })
  }
  if (conflicts.isNotEmpty()) return null
  return aggregateStructures(structures.map(Pair<String, DatabaseStructure>::second))
}
