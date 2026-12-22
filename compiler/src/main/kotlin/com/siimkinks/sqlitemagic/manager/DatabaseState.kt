package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.CompilerOptions
import java.io.File

internal fun databaseState(options: CompilerOptions): List<String> {
  val projectDirectory = options.projectDir?.let(::File)
  val mainModuleDirectory = options.mainModulePath?.let(::File)
  val publishedStructureDirectories = listOfNotNull(
    projectDirectory.takeIf { options.structureInputDirectories.isEmpty() },
    mainModuleDirectory.takeIf { options.structureOutputDirectory == null }
  )
  val publishedStructures = publishedStructureDirectories.flatMap { directory ->
    directory
      .resolve("db")
      .files { it.name.startsWith("latest_") && it.extension == "struct" }
  }
  val stagedStructures = (options.structureInputDirectories + listOfNotNull(options.structureOutputDirectory))
    .flatMap { File(it).files() }
  val structures = (publishedStructures + stagedStructures).map(File::pathAndText)
  return when {
    DebugMigrationConfiguration.from(options).enabled -> structures + debugMigrationState(
      projectDirectory = projectDirectory,
      mainModuleDirectory = mainModuleDirectory,
      variantName = options.variantName
    )
    else -> structures
  }
}

private fun debugMigrationState(
  projectDirectory: File?,
  mainModuleDirectory: File?,
  variantName: String?
): List<String> {
  val databaseDirectories = listOfNotNull(projectDirectory, mainModuleDirectory).map { it.resolve("db") }
  val history = databaseDirectories
    .flatMap { listOf(it.resolve("latest.struct"), it.resolve("latest_$variantName.version")) }
    .filter(File::isFile)
  val migrations = projectDirectory
    ?.resolve("src/$variantName/assets")
    ?.files { it.extension == "sql" }
    .orEmpty()
  val changeMarkers = databaseDirectories.flatMap { directory -> directory.files { it.extension == "changed" } }
  return (history + migrations).map(File::pathAndText) + changeMarkers.map(File::getPath)
}

private fun File.files(predicate: (File) -> Boolean = { true }) = listFiles { it.isFile && predicate(it) }
  .orEmpty()
  .sortedBy(File::getName)

private fun File.pathAndText() = "$path\n${readText()}"
