package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.CompilerOptions
import java.io.File

internal fun databaseState(options: CompilerOptions): List<String> {
  val projectDirectory = options.projectDir?.let(::File)
  val structures = (options.structureInputDirectories + listOfNotNull(options.structureOutputDirectory))
    .flatMap { File(it).files() }
    .map(File::pathAndText)
  val configuration = DebugMigrationConfiguration.from(options)
  return when {
    configuration.enabled && projectDirectory != null -> {
      structures + debugMigrationState(
        projectDirectory = projectDirectory,
        configuration = configuration
      )
    }
    else -> structures
  }
}

private fun debugMigrationState(
  projectDirectory: File,
  configuration: DebugMigrationConfiguration
): List<String> {
  val history = listOf(configuration.baselinePath, configuration.versionPath)
    .map(projectDirectory::resolve)
    .filter(File::isFile)
  val scripts = projectDirectory
    .resolve(configuration.scriptsPath)
    .files { it.extension == "sql" }
  return (history + scripts).map(File::pathAndText)
}

private fun File.files(predicate: (File) -> Boolean = { true }) = listFiles { it.isFile && predicate(it) }
  .orEmpty()
  .sortedBy(File::getName)

private fun File.pathAndText() = "$path\n${readText()}"
