package com.siimkinks.sqlitemagic.manager

import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.dbconfig.DatabaseMetadata
import java.io.File
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

internal class StructureStagingTest {
  @TempDir
  lateinit var directory: File

  @Test
  fun `stages the schema and version of a main database`() {
    stageStructure(
      directory = directory,
      database = mockGeneratedDatabaseElement().copy(
        databaseMetadata = DatabaseMetadata(
          dbName = null,
          dbVersion = 7
        )
      ),
      structure = databaseStructure("books")
    )

    assertThat(stagedFiles()).containsExactly(
      "latest.struct", DatabaseStructureJson.write(databaseStructure("books")),
      "latest.version", "7"
    )
  }

  @Test
  fun `a submodule replaces what the module staged before`() {
    listOf(null, "Old", "Feature").forEach { name ->
      stageStructure(
        directory = directory,
        database = mockGeneratedDatabaseElement().copy(submoduleName = name),
        structure = databaseStructure("books")
      )
    }

    assertThat(stagedFiles()).containsExactly(
      "latest_feature.struct", DatabaseStructureJson.write(databaseStructure("books"))
    )
  }

  private fun stagedFiles() = directory
    .listFiles()
    .orEmpty()
    .associate { it.name to it.readText() }
}
