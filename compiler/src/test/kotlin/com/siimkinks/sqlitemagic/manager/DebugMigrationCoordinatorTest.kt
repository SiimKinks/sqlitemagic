package com.siimkinks.sqlitemagic.manager

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.google.common.truth.Truth.assertThat
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.KSNode
import com.siimkinks.sqlitemagic.CompilerOptions
import com.siimkinks.sqlitemagic.Environment
import com.siimkinks.sqlitemagic.dbconfig.SubmoduleDatabaseMetadata
import com.siimkinks.sqlitemagic.index.mockSqliteIdentifier
import com.siimkinks.sqlitemagic.index.mockSqliteSchemaIdentity
import com.siimkinks.sqlitemagic.model.ModelCollectionStep
import com.siimkinks.sqlitemagic.transformer.transformerCollectionProcessingSteps
import com.siimkinks.sqlitemagic.utils.SqliteMagicCompilation
import com.siimkinks.sqlitemagic.utils.SqliteMagicSources.PACKAGE
import com.siimkinks.sqlitemagic.utils.debugMigrationOptions
import com.siimkinks.sqlitemagic.utils.isOk
import com.siimkinks.sqlitemagic.view.mockViewElement
import com.tschuchort.compiletesting.SourceFile
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText

internal class DebugMigrationCoordinatorTest {
  @TempDir
  lateinit var temporaryDirectory: Path

  @ParameterizedTest
  @ValueSource(strings = ["freeDebug", "paidDebug"])
  fun `each flavor upgrades its own previous schema`(first: String) {
    val versions = mapOf("freeDebug" to 1009, "paidDebug" to 1010)
    val configurations = versions.keys
      .sortedBy { it != first }
      .associateWith { name ->
        debugMigrationConfiguration(temporaryDirectory)
          .copy(variantName = name)
      }
    for ((name, configuration) in configurations) {
      debugMigrationCoordinator(configuration)
        .handle(
          database = debugMainDatabase,
          structure = databaseStructure("catalog")
        )
      temporaryDirectory
        .resolve("db/latest_$name.version")
        .writeText(versions.getValue(name).toString())
    }
    for ((name, configuration) in configurations) {
      val next = versions.getValue(name) + 1
      val result = debugMigrationCoordinator(configuration)
        .handle(
          database = debugMainDatabase,
          structure = databaseStructure("catalog", "items")
        )
      assertThat(result).isEqualTo(DebugMigrationOutcome(databaseVersionOverride = next))
      val sql = temporaryDirectory
        .resolve("${configuration.scriptsPath}/$next.sql")
        .readLines()
      BundledSQLiteDriver()
        .open(":memory:")
        .use { connection ->
          connection.execSQL("CREATE TABLE catalog (id INTEGER PRIMARY KEY)")
          connection.execSQL("INSERT INTO catalog VALUES (42)")
          sql.forEach(connection::execSQL)
          assertThat(connection.longs("SELECT id FROM catalog UNION ALL SELECT id FROM items")).containsExactly(42L)
        }
    }
  }

  @ParameterizedTest
  @ValueSource(strings = ["debug", "freeDebug"])
  fun `the first build continues from the separate schemas that 3_1_0 recorded`(variant: String) {
    val previous = mapOf(
      "latest.struct" to databaseStructure("books"),
      "latest_feature.struct" to databaseStructure("tags")
    )
    previous.forEach { (name, structure) ->
      DatabaseStructureJson.write(
        file = temporaryDirectory.resolve("db/$name").toFile(),
        structure = structure
      )
    }
    val result = debugMigrationCoordinator(debugMigrationConfiguration(temporaryDirectory).copy(variantName = variant))
      .handle(
        database = debugMainDatabase.copy(
          submodules = listOf(
            SubmoduleDatabaseMetadata(
              moduleName = "Feature",
              managerQualifiedName = "com.siimkinks.sqlitemagic.FeatureGeneratedClassesManager"
            )
          )
        ),
        structure = databaseStructure("books", "tags", "notes")
      )
    assertThat(result).isEqualTo(DebugMigrationOutcome(databaseVersionOverride = 1001))
    assertThat(temporaryDirectory.resolve("src/$variant/assets/1001.sql").readLines()).isEqualTo(
      planSchemaMigration(
        previous = DatabaseStructure(),
        current = databaseStructure("notes")
      ).statements
    )
  }

  @ParameterizedTest(name = "shared={0}")
  @ValueSource(booleans = [true, false])
  fun `a debug write failure only warns and a shared database still stages its release schema`(isShared: Boolean) {
    val staging = temporaryDirectory.resolve("staged")
    val configuration = debugMigrationConfiguration(
      projectDirectory = temporaryDirectory,
      structureOutputDirectory = staging,
      isShared = isShared
    )
    DatabaseStructureJson.write(
      file = temporaryDirectory.resolve(configuration.baselinePath).toFile(),
      structure = DatabaseStructure()
    )
    val scripts = temporaryDirectory.resolve(configuration.scriptsPath)
    scripts.parent.createDirectories()
    scripts.writeText("blocked")
    val warnings = mutableListOf<String>()
    val structure = structureOf(debugMainDatabase)

    val outcome = DebugMigrationCoordinator(
      configuration = configuration,
      logger = warningLogger(warnings)
    ).handle(
      database = debugMainDatabase,
      structure = structure
    )

    assertThat(outcome).isEqualTo(DebugMigrationOutcome(isFailed = true))
    assertThat(warnings.single()).startsWith("Failed to automatically migrate database: ")
    assertThat(DatabaseStructureJson.read(staging.resolve("latest.struct").toFile()))
      .isEqualTo(structure.takeIf { isShared })
  }

  @ParameterizedTest(name = "debug migrations={0}")
  @ValueSource(booleans = [true, false])
  fun `a submodule only stages its complete schema`(migrateDebug: Boolean) {
    val submoduleDirectory = temporaryDirectory.resolve("feature")
    val structureOutputDirectory = temporaryDirectory.resolve("staged")
    val staleStructure = DatabaseStructure(
      tables = mapOf(
        "stale_items" to TableStructure(name = "stale_items")
      )
    )
    DatabaseStructureJson.write(
      file = structureOutputDirectory.resolve("latest_feature.struct").toFile(),
      structure = staleStructure
    )
    DatabaseStructureJson.write(
      file = structureOutputDirectory.resolve("latest_old.struct").toFile(),
      structure = staleStructure
    )

    val configuration = debugMigrationConfiguration(
      projectDirectory = submoduleDirectory,
      migrateDebug = migrateDebug,
      structureOutputDirectory = structureOutputDirectory
    )
    val database = debugMainDatabase
      .copy(submoduleName = "Feature")

    assertThat(
      runDebugMigration(
        configuration = configuration,
        database = database
      )
    ).isEqualTo(DebugMigrationOutcome())
    assertThat(
      DatabaseStructureJson.read(
        structureOutputDirectory.resolve("latest_feature.struct").toFile()
      )
    ).isEqualTo(structureOf(database))
    assertThat(
      structureOutputDirectory
        .resolve("latest_old.struct")
        .exists()
    ).isFalse()
    assertThat(submoduleDirectory.exists()).isFalse()
  }

  @Test
  fun `retains an identical staged submodule structure while replacing stale state`() {
    val submoduleDirectory = temporaryDirectory.resolve("feature")
    val stagingDirectory = temporaryDirectory.resolve("staged")
    val configuration = debugMigrationConfiguration(
      projectDirectory = submoduleDirectory,
      migrateDebug = false,
      structureOutputDirectory = stagingDirectory
    )
    val database = debugMainDatabase
      .copy(submoduleName = "feature")
    val currentFile = stagingDirectory.resolve("latest_feature.struct").toFile()
    DatabaseStructureJson.write(
      file = currentFile,
      structure = structureOf(database)
    )
    val originalBytes = currentFile.readBytes()
    val originalTimestamp = 946684800000L
    check(currentFile.setLastModified(originalTimestamp))
    val staleStructure = stagingDirectory.resolve("latest_old.struct").toFile()
    staleStructure.writeText("stale")

    assertThat(
      runDebugMigration(
        configuration = configuration,
        database = database
      )
    ).isEqualTo(DebugMigrationOutcome())
    assertThat(currentFile.readBytes()).isEqualTo(originalBytes)
    assertThat(currentFile.lastModified()).isEqualTo(originalTimestamp)
    assertThat(staleStructure.exists()).isFalse()
  }

  @Test
  fun `publishes a complete staged main snapshot without debug migration`() {
    val structureOutputDirectory = temporaryDirectory.resolve("staged")
    val configuration = debugMigrationConfiguration(
      projectDirectory = temporaryDirectory,
      migrateDebug = false,
      structureOutputDirectory = structureOutputDirectory
    )
    val database = debugMainDatabase.copy(
      databaseMetadata = debugMainDatabase.databaseMetadata.copy(dbVersion = 7),
      views = listOf(mockView(name = "main_view"))
    )

    assertThat(
      runDebugMigration(
        configuration = configuration,
        database = database
      )
    ).isEqualTo(DebugMigrationOutcome())
    assertThat(
      DatabaseStructureJson.read(
        structureOutputDirectory
          .resolve("latest.struct")
          .toFile()
      )
    ).isEqualTo(structureOf(database))
    assertThat(
      structureOutputDirectory
        .resolve("latest.version")
        .readText()
    ).isEqualTo("7")
  }

  @Test
  fun `uses the default debug version for an initial unchanged main database`() {
    val configuration = debugMigrationConfiguration(projectDirectory = temporaryDirectory)
    val database = debugMainDatabase
    DatabaseStructureJson.write(
      file = temporaryDirectory
        .resolve("db/latest.struct")
        .toFile(),
      structure = structureOf(database)
    )

    assertThat(
      runDebugMigration(
        configuration = configuration,
        database = database
      )
    ).isEqualTo(DebugMigrationOutcome(databaseVersionOverride = 1000))
  }

  @Test
  fun `keeps only the latest ten debug version steps`() {
    val configuration = debugMigrationConfiguration(projectDirectory = temporaryDirectory)
    val database = debugMainDatabase
    DatabaseStructureJson.write(
      file = temporaryDirectory.resolve("db/latest.struct").toFile(),
      structure = structureOf(database)
    )
    val versionFile = temporaryDirectory.resolve("db/latest_debug.version").toFile()
    versionFile.parentFile.mkdirs()
    versionFile.writeText("1020")
    val assetsDirectory = temporaryDirectory.resolve("src/debug/assets").toFile()
    check(assetsDirectory.mkdirs())
    (1001..1020)
      .filter { it != 1002 }
      .forEach { version ->
        assetsDirectory.resolve("$version.sql").writeText("-- migration $version\n")
      }
    val preservedFiles = listOf(
      "1.sql",
      "1000.sql",
      "1022.sql",
      "1001.txt",
      "01001.sql",
      "other1001.sql",
      "seed.sql"
    )
    preservedFiles.forEach { assetsDirectory.resolve(it).writeText("preserved") }
    val preservedDirectory = assetsDirectory.resolve("1002.sql/nested.txt")
    check(preservedDirectory.parentFile.mkdirs())
    preservedDirectory.writeText("preserved directory")
    val releaseFile = temporaryDirectory.resolve("src/release/assets/1001.sql").toFile()
    check(releaseFile.parentFile.mkdirs())
    releaseFile.writeText("release migration")

    assertThat(
      runDebugMigration(
        configuration = configuration,
        database = database
      )
    ).isEqualTo(
      DebugMigrationOutcome(databaseVersionOverride = 1020)
    )

    val retainedFiles = (1011..1020).map { "$it.sql" }
    assertThat(
      assetsDirectory
        .listFiles()
        .orEmpty()
        .map(File::getName)
    ).containsExactlyElementsIn(
      buildList {
        addAll(retainedFiles)
        addAll(preservedFiles)
        add("1002.sql")
      }
    )
    retainedFiles.forEach { name ->
      val version = name.removeSuffix(".sql")
      assertThat(assetsDirectory.resolve(name).readText()).isEqualTo("-- migration $version\n")
    }
    assertThat(preservedDirectory.readText()).isEqualTo("preserved directory")
    assertThat(releaseFile.readText()).isEqualTo("release migration")
  }

  @Test
  fun `reports migration warnings through the KSP logger`() {
    val database = debugMainDatabase
    val currentStructure = structureOf(database)
    DatabaseStructureJson.write(
      file = temporaryDirectory
        .resolve("db/latest.struct")
        .toFile(),
      structure = DatabaseStructure(
        tables = mapOf(
          "legacy_items" to migrationTable(
            name = "legacy_items",
            columns = listOf(
              currentStructure.tables
                .getValue("debug_items")
                .columns
                .single(ColumnStructure::id)
            )
          )
        )
      )
    )
    val warnings = mutableListOf<String>()

    DebugMigrationCoordinator(
      configuration = debugMigrationConfiguration(projectDirectory = temporaryDirectory),
      logger = warningLogger(warnings)
    )
      .handle(
        database = database,
        structure = currentStructure
      )

    assertThat(warnings).containsExactly(
      "Migration drops table legacy_items with its rows; if it was renamed to debug_items, edit the migration SQL " +
          "to keep them."
    )
  }

  @Test
  fun `increments and persists the debug version after a main migration`() {
    val configuration = debugMigrationConfiguration(projectDirectory = temporaryDirectory)
    val database = debugMainDatabase
    DatabaseStructureJson.write(
      file = temporaryDirectory
        .resolve("db/latest.struct")
        .toFile(),
      structure = DatabaseStructure()
    )
    temporaryDirectory
      .resolve("db/latest_debug.version")
      .toFile()
      .apply {
        parentFile.mkdirs()
        writeText("1020")
      }
    val assetsDirectory = temporaryDirectory.resolve("src/debug/assets").toFile()
    check(assetsDirectory.mkdirs())
    (1001..1020).forEach { version ->
      assetsDirectory.resolve("$version.sql").writeText("-- migration $version\n")
    }

    assertThat(
      runDebugMigration(
        configuration = configuration,
        database = database
      )
    ).isEqualTo(DebugMigrationOutcome(databaseVersionOverride = 1021))
    assertThat(
      temporaryDirectory
        .resolve("db/latest_debug.version")
        .readText()
    ).isEqualTo("1021")
    assertThat(
      temporaryDirectory
        .resolve("src/debug/assets/1021.sql")
        .exists()
    ).isTrue()
    assertThat(
      assetsDirectory
        .listFiles()
        .orEmpty()
        .map(File::getName)
    ).containsExactlyElementsIn((1012..1021).map { "$it.sql" })
  }

  @Test
  fun `a shared main database keeps its debug scripts with the database metadata and stages its release schema`() {
    val stagedDirectory = temporaryDirectory.resolve("staged")
    val configuration = debugMigrationConfiguration(
      projectDirectory = temporaryDirectory,
      structureOutputDirectory = stagedDirectory,
      isShared = true
    )
    DatabaseStructureJson.write(
      file = temporaryDirectory.resolve("db/latest-shared.struct").toFile(),
      structure = DatabaseStructure()
    )

    val outcome = runDebugMigration(
      configuration = configuration,
      database = debugMainDatabase
    )

    assertThat(outcome).isEqualTo(DebugMigrationOutcome(databaseVersionOverride = 1001))
    assertThat(filesOf(temporaryDirectory)).containsExactly(
      "db/latest-shared.struct",
      "db/latest_shared.version",
      "db/debug/1001.sql",
      "staged/latest.struct",
      "staged/latest.version"
    )
    assertThat(
      listOf("db/latest_shared.version", "staged/latest.version")
        .map(temporaryDirectory::resolve)
        .map(Path::readText)
    ).isEqualTo(listOf("1001", "1"))
  }

  @Test
  fun `completion failure restores migration artifacts and version`() {
    val configuration = debugMigrationConfiguration(projectDirectory = temporaryDirectory)
    val database = debugMainDatabase
      .copy(views = listOf(mockView(name = "new_view")))
    val previous = structureOf(database)
      .copy(
        views = mapOf("old_view" to ViewStructure(name = "old_view"))
      )
    val structureFile = temporaryDirectory
      .resolve("db/latest-debug.struct")
      .toFile()
    DatabaseStructureJson.write(
      file = structureFile,
      structure = previous
    )
    val versionFile = temporaryDirectory
      .resolve("db/latest_debug.version")
      .toFile()
    versionFile.writeText("1020")
    val assetsDirectory = temporaryDirectory
      .resolve("src/debug/assets")
      .toFile()
    check(assetsDirectory.mkdirs())
    val expiredSqlFile = assetsDirectory.resolve("1001.sql")
    expiredSqlFile.writeText("old debug migration\n")
    val sqlFile = assetsDirectory.resolve("1021.sql")
    sqlFile.writeText("previous sql\n")
    val failure = IOException("manager generation failed")

    val actual = assertThrows<IOException> {
      debugMigrationCoordinator(configuration)
        .handle(
          database = database,
          structure = structureOf(database),
          completion = { outcome ->
            assertThat(outcome)
              .isEqualTo(DebugMigrationOutcome(databaseVersionOverride = 1021))
            throw failure
          }
        )
    }

    assertThat(actual)
      .isSameInstanceAs(failure)
    assertThat(DatabaseStructureJson.read(structureFile))
      .isEqualTo(previous)
    assertThat(versionFile.readText())
      .isEqualTo("1020")
    assertThat(expiredSqlFile.readText())
      .isEqualTo("old debug migration\n")
    assertThat(sqlFile.readText())
      .isEqualTo("previous sql\n")
  }

  @Test
  fun `view-only debug rename advances version without publishing view resources`() {
    val configuration = debugMigrationConfiguration(projectDirectory = temporaryDirectory)
    val database = debugMainDatabase
      .copy(views = listOf(mockView(name = "new_view")))
    val previous = structureOf(database)
      .copy(
        views = mapOf("old_view" to ViewStructure(name = "old_view"))
      )
    DatabaseStructureJson.write(
      file = temporaryDirectory
        .resolve("db/latest.struct")
        .toFile(),
      structure = previous
    )
    temporaryDirectory
      .resolve("db/latest_debug.version")
      .writeText("1007")

    assertThat(
      runDebugMigration(
        configuration = configuration,
        database = database
      )
    ).isEqualTo(DebugMigrationOutcome(databaseVersionOverride = 1008))
    assertThat(
      temporaryDirectory
        .resolve("db/latest_debug.version")
        .readText()
    ).isEqualTo("1008")
    assertThat(
      temporaryDirectory
        .resolve("src/debug/assets/1008.sql")
        .exists()
    ).isFalse()
  }

  @Test
  fun `restores stale staged structures when replacement fails`() {
    val submoduleDirectory = temporaryDirectory.resolve("feature")
    val stagingDirectory = temporaryDirectory.resolve("staged")
    val blockedTarget = stagingDirectory.resolve("latest_feature.struct")
    blockedTarget.createDirectories()
    val staleStructure = stagingDirectory
      .resolve("latest_old.struct")
      .toFile()
    staleStructure.writeText("stale structure")
    val configuration = debugMigrationConfiguration(
      projectDirectory = submoduleDirectory,
      migrateDebug = false,
      structureOutputDirectory = stagingDirectory
    )
    val database = debugMainDatabase
      .copy(submoduleName = "feature")

    assertThrows<Exception> {
      runDebugMigration(
        configuration = configuration,
        database = database
      )
    }

    assertThat(staleStructure.readText())
      .isEqualTo("stale structure")
    assertThat(blockedTarget.isDirectory())
      .isTrue()
  }

  private fun warningLogger(warnings: MutableList<String>) = object : KSPLogger {
    override fun logging(message: String, symbol: KSNode?) = Unit

    override fun info(message: String, symbol: KSNode?) = Unit

    override fun warn(message: String, symbol: KSNode?) {
      warnings += message
    }

    override fun error(message: String, symbol: KSNode?) = Unit

    override fun exception(e: Throwable) = Unit
  }

  private fun mockView(name: String) = mockViewElement(
    identity = mockSqliteSchemaIdentity(identifier = mockSqliteIdentifier(rawName = name))
  )

  private fun debugMigrationConfiguration(
    projectDirectory: Path,
    migrateDebug: Boolean = true,
    structureOutputDirectory: Path? = null,
    isShared: Boolean = false
  ) = DebugMigrationConfiguration.from(
    CompilerOptions.from(
      debugMigrationOptions(
        projectDirectory = projectDirectory,
        migrateDebug = migrateDebug,
        structureOutputDirectory = structureOutputDirectory,
        isShared = isShared
      )
    )
  )

  private fun filesOf(directory: Path) = directory
    .toFile()
    .walk()
    .filter(File::isFile)
    .map { it.toRelativeString(directory.toFile()) }
    .toList()

  private fun debugMigrationCoordinator(configuration: DebugMigrationConfiguration) = DebugMigrationCoordinator(
    configuration = configuration,
    logger = DEBUG_MAIN_DATABASE.logger
  )

  private val debugMainDatabase get() = DEBUG_MAIN_DATABASE.database

  private fun runDebugMigration(
    configuration: DebugMigrationConfiguration,
    database: GeneratedDatabaseElement
  ) = debugMigrationCoordinator(configuration)
    .handle(
      database = database,
      structure = structureOf(database)
    )

  private fun structureOf(database: GeneratedDatabaseElement) = DatabaseStructure.from(
    orderedTables = CreationOrderedTables.from(database.tables),
    indexes = database.indices,
    views = database.views
  )

  private companion object {
    val DEBUG_MAIN_DATABASE by lazy {
      SqliteMagicCompilation
        .compile(
          SourceFile.kotlin(
            name = "DebugMainDatabase.kt",
            contents = """
              package $PACKAGE

              import com.siimkinks.sqlitemagic.annotation.Id
              import com.siimkinks.sqlitemagic.annotation.Table

              @Table("debug_items")
              data class DebugItem(
                @Id val id: Long,
                val name: String
              )
            """
          ),
          processingStepsFactory = ::migrationCollectionSteps
        )
        .isOk()
        .environment
        .let { environment ->
          DebugMainDatabase(
            logger = environment.logger,
            database = environment.generatedDatabaseElement()
          )
        }
    }
  }

  private class DebugMainDatabase(
    val logger: KSPLogger,
    val database: GeneratedDatabaseElement
  )
}

private fun migrationCollectionSteps(environment: Environment) =
  transformerCollectionProcessingSteps(environment) + ModelCollectionStep(environment)
