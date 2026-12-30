package com.siimkinks.sqlitemagic.manager

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File

internal class DebugMigrationCoordinatorTest {
  @TempDir
  lateinit var directory: File

  private val databaseDirectory get() = directory.resolve("db")
  private val warnings = mutableListOf<String>()

  @ParameterizedTest
  @ValueSource(strings = ["freeDebug", "paidDebug"])
  fun `each variant upgrades its own previous schema`(first: String) {
    val versions = mapOf("freeDebug" to 1009, "paidDebug" to 1010)
    val variants = versions.keys.sortedBy { it != first }
    for (variant in variants) {
      migrate(
        structure = databaseStructure("catalog"),
        variantName = variant
      )
      write(
        path = "debug/$variant/latest.version",
        text = versions.getValue(variant).toString()
      )
    }
    for (variant in variants) {
      val next = versions.getValue(variant) + 1

      val actual = migrate(
        structure = databaseStructure("catalog", "items"),
        variantName = variant
      )

      assertThat(actual).isEqualTo(next to listOf("$next.sql"))
      BundledSQLiteDriver()
        .open(":memory:")
        .use { connection ->
          connection.execSQL("CREATE TABLE catalog (id INTEGER PRIMARY KEY)")
          connection.execSQL("INSERT INTO catalog VALUES (42)")
          databaseDirectory
            .resolve("debug/$variant/$next.sql")
            .readLines()
            .forEach(connection::execSQL)
          assertThat(connection.longs("SELECT id FROM catalog UNION ALL SELECT id FROM items")).containsExactly(42L)
        }
    }
  }

  @ParameterizedTest
  @ValueSource(strings = ["debug", "freeDebug"])
  fun `the first build continues from the history that 3_1_0 recorded`(variant: String) {
    write(
      path = "latest.struct",
      text = """
        {
          "tables": {
            "books": {
              "name": "books",
              "schema": "CREATE TABLE IF NOT EXISTS \"books\" (\"id\" INTEGER PRIMARY KEY)",
              "columns": [{"id": true, "name": "id", "sqlType": "INTEGER", "schema": "\"id\" INTEGER PRIMARY KEY"}]
            }
          },
          "views": {"retired_view": {"name": "retired_view", "schema": "main", "module": null}}
        }
      """.trimIndent()
    )
    write(
      path = "latest_feature.struct",
      text = DatabaseStructureJson.write(databaseStructure("tags"))
    )
    write(
      path = "latest_$variant.version",
      text = "1007"
    )

    val actual = migrate(
      structure = databaseStructure("books", "tags", "notes"),
      variantName = variant
    )

    assertThat(actual).isEqualTo(1008 to listOf("1008.sql"))
    assertThat(databaseDirectory.resolve("debug/$variant/1008.sql").readLines()).isEqualTo(
      planSchemaMigration(
        previous = DatabaseStructure(),
        current = databaseStructure("notes")
      ).statements
    )
  }

  @Test
  fun `starts at version 1000 and keeps the version until the persistent schema changes`() {
    val structures = listOf(
      databaseStructure("books"),
      databaseStructure("books"),
      databaseStructure("books").copy(
        temporaryTables = mapOf("session" to TableStructure(name = "session")),
        temporaryViews = mapOf("session_view" to ViewStructure(name = "session_view"))
      ),
      databaseStructure("books").copy(views = mapOf("book_view" to ViewStructure(name = "book_view"))),
      databaseStructure("books", "notes")
    )

    assertThat(structures.map(::migrate))
      .containsExactly(
        1000 to emptyList<String>(),
        1000 to emptyList<String>(),
        1000 to emptyList<String>(),
        1001 to emptyList<String>(),
        1002 to listOf("1002.sql")
      )
      .inOrder()
    assertThat(DatabaseStructureJson.read(databaseDirectory.resolve("debug/debug/latest.struct")))
      .isEqualTo(structures.last())
  }

  @Test
  fun `keeps only the latest ten scripts`() {
    migrate(databaseStructure("books"))
    write(
      path = "debug/debug/latest.version",
      text = "1020"
    )
    (1001..1020).forEach { version ->
      write(
        path = "debug/debug/$version.sql",
        text = "-- migration $version\n"
      )
    }

    val actual = migrate(databaseStructure("books", "notes"))

    val scripts = (1012..1021).map { "$it.sql" }
    assertThat(actual).isEqualTo(1021 to scripts)
    assertThat(history().keys).containsExactlyElementsIn(scripts + listOf("latest.struct", "latest.version"))
  }

  @Test
  fun `reports migration warnings`() {
    migrate(databaseStructure("books", "notes"))

    migrate(databaseStructure("books"))

    assertThat(warnings).containsExactly(
      "Migration drops table notes with its rows. Edit the migration SQL to keep them."
    )
  }

  @Test
  fun `a failed migration only warns, restores the history and is retried`() {
    migrate(databaseStructure("books"))
    val previous = history()
    val blocked = databaseDirectory.resolve("debug/debug/1001.sql")
    check(blocked.mkdirs())

    val failed = migrate(databaseStructure("books", "notes"))
    val restored = history()
    check(blocked.delete())
    val retried = migrate(databaseStructure("books", "notes"))

    assertThat(failed).isNull()
    assertThat(warnings.single()).startsWith("Failed to automatically migrate database: ")
    assertThat(restored).isEqualTo(previous)
    assertThat(retried).isEqualTo(1001 to listOf("1001.sql"))
  }

  private fun migrate(structure: DatabaseStructure) = migrate(
    structure = structure,
    variantName = "debug"
  )

  private fun migrate(
    structure: DatabaseStructure,
    variantName: String
  ): Pair<Int, List<String>>? {
    val structureFile = directory.resolve("latest.struct")
    DatabaseStructureJson.write(
      file = structureFile,
      structure = structure
    )
    return DebugMigrationCoordinator
      .migrate(
        databaseDirectory = databaseDirectory,
        variantName = variantName,
        currentStructureFile = structureFile,
        warn = warnings::add
      )
      ?.let { it.version to it.scripts.map(File::getName) }
  }

  private fun write(
    path: String,
    text: String
  ) = databaseDirectory
    .resolve(path)
    .apply { parentFile.mkdirs() }
    .writeText(text)

  private fun history() = databaseDirectory
    .resolve("debug/debug")
    .listFiles(File::isFile)
    .orEmpty()
    .associate { it.name to it.readText() }
}
