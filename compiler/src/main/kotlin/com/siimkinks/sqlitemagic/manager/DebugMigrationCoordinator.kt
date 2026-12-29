package com.siimkinks.sqlitemagic.manager

import com.google.devtools.ksp.processing.KSPLogger
import com.siimkinks.sqlitemagic.CompilerOptions
import com.siimkinks.sqlitemagic.manager.DebugMigrationOutcome.Companion.NO_DATABASE_VERSION_OVERRIDE
import java.io.File
import java.util.Locale

private const val INITIAL_DEBUG_DATABASE_VERSION = 1000
private const val DEBUG_MIGRATION_HISTORY_LIMIT = 10

internal data class DebugMigrationConfiguration(
  val enabled: Boolean,
  val projectDir: String?,
  val variantName: String?,
  val structureOutputDirectory: String?,
  val isShared: Boolean
) {
  val baselinePath get() = "db/latest-$variantName.struct"
  val versionPath get() = "db/latest_$variantName.version"
  val scriptsPath
    get() = when {
      isShared -> "db/debug"
      else -> "src/$variantName/assets"
    }

  companion object {
    fun from(options: CompilerOptions) = DebugMigrationConfiguration(
      enabled = (options.isDebugVariant || options.isShared) && options.migrateDebug,
      projectDir = options.projectDir,
      variantName = options.variantName,
      structureOutputDirectory = options.structureOutputDirectory,
      isShared = options.isShared
    )
  }
}

internal data class DebugMigrationOutcome(
  val databaseVersionOverride: Int? = null,
  val isFailed: Boolean = false
) {
  companion object {
    val NO_DATABASE_VERSION_OVERRIDE = DebugMigrationOutcome()
  }
}

internal class DebugMigrationCoordinator(
  private val configuration: DebugMigrationConfiguration,
  private val logger: KSPLogger
) {
  fun handle(
    database: GeneratedDatabaseElement,
    structure: DatabaseStructure,
    completion: (DebugMigrationOutcome) -> Unit = {}
  ): DebugMigrationOutcome {
    if (database.isSubmodule || !configuration.enabled) {
      stageStructure(
        database = database,
        structure = structure,
        completion = { completion(NO_DATABASE_VERSION_OVERRIDE) }
      )
      return NO_DATABASE_VERSION_OVERRIDE
    }

    val projectDir = configuration.projectDir
    if (projectDir == null || configuration.variantName == null) {
      logger.warn("Skipping automatic debug migrations: project directory and variant name are required")
      completion(NO_DATABASE_VERSION_OVERRIDE)
      return NO_DATABASE_VERSION_OVERRIDE
    }

    if (configuration.isShared) {
      stageStructure(
        database = database,
        structure = structure
      )
    }
    val scriptsDirectory = File(projectDir, configuration.scriptsPath)
    val transaction = FileSnapshotTransaction()
    val databaseVersion = try {
      migrate(
        projectDir = projectDir,
        scriptsDirectory = scriptsDirectory,
        database = database,
        structure = structure,
        transaction = transaction
      )
    } catch (exception: Exception) {
      transaction.restore(exception)
      logger.warn("Failed to automatically migrate database: ${exception.message}")
      return DebugMigrationOutcome(isFailed = true).also(completion)
    }
    val outcome = DebugMigrationOutcome(databaseVersionOverride = databaseVersion)
    try {
      completion(outcome)
    } catch (exception: Exception) {
      transaction.restore(exception)
      throw exception
    }
    pruneDebugMigrationHistory(
      scriptsDirectory = scriptsDirectory,
      latestVersion = databaseVersion
    )
    return outcome
  }

  private fun migrate(
    projectDir: String,
    scriptsDirectory: File,
    database: GeneratedDatabaseElement,
    structure: DatabaseStructure,
    transaction: FileSnapshotTransaction
  ): Int {
    val versionFile = File(projectDir, configuration.versionPath)
    val latestVersion = versionFile
      .takeIf(File::isFile)
      ?.readText()
      ?.toInt()
      ?: INITIAL_DEBUG_DATABASE_VERSION
    val nextVersion = latestVersion + 1
    val baselineFile = File(projectDir, configuration.baselinePath)
    val migrationHappened = MigrationsHandler(
      currentStructure = structure,
      previousStructure = when {
        baselineFile.isFile -> DatabaseStructureJson.read(baselineFile)
        else -> formerBaseline(
          directory = File(projectDir, "db"),
          database = database
        )
      },
      outputStructureFile = baselineFile,
      migrationOutputFile = scriptsDirectory.resolve("$nextVersion.sql"),
      transaction = transaction,
      warn = logger::warn
    ).migrate()
    if (!migrationHappened) return latestVersion
    transaction.writeTextIfChanged(
      file = versionFile,
      text = nextVersion.toString()
    )
    return nextVersion
  }

  private fun stageStructure(
    database: GeneratedDatabaseElement,
    structure: DatabaseStructure,
    completion: () -> Unit = {}
  ) {
    val transaction = FileSnapshotTransaction()
    try {
      configuration.structureOutputDirectory?.let { path ->
        val directory = File(path)
        val structureFile = directory.resolve(
          database
            .submoduleName
            ?.let(::submoduleStructureFileName)
            ?: "latest.struct"
        )
        directory
          .listFiles()
          .orEmpty()
          .filter { it.isFile && it != structureFile && it.extension == "struct" }
          .forEach(transaction::delete)
        transaction.writeTextIfChanged(
          file = structureFile,
          text = DatabaseStructureJson.write(structure)
        )
        if (!database.isSubmodule) {
          transaction.writeTextIfChanged(
            file = directory.resolve("latest.version"),
            text = database.databaseVersion.toString()
          )
        }
      }
      completion()
    } catch (exception: Exception) {
      transaction.restore(exception)
      throw exception
    }
  }
}

internal fun submoduleStructureFileName(name: String) = "latest_${name.lowercase(Locale.ROOT)}.struct"

private fun formerBaseline(
  directory: File,
  database: GeneratedDatabaseElement
): DatabaseStructure? {
  val main = DatabaseStructureJson.read(directory.resolve("latest.struct")) ?: return null
  val submodules = database.submodules.mapNotNull { module ->
    DatabaseStructureJson.read(directory.resolve(submoduleStructureFileName(module.moduleName)))
  }
  return aggregateStructures(listOf(main) + submodules)
}

private fun pruneDebugMigrationHistory(
  scriptsDirectory: File,
  latestVersion: Int
) {
  val lastExpiredVersion = latestVersion - DEBUG_MIGRATION_HISTORY_LIMIT
  scriptsDirectory
    .listFiles()
    .orEmpty()
    .filter { file ->
      val version = file.nameWithoutExtension.toIntOrNull()
      version != null &&
          version > INITIAL_DEBUG_DATABASE_VERSION &&
          version <= lastExpiredVersion &&
          file.isFile && file.name == "$version.sql"
    }
    .forEach(File::delete)
}
