package com.siimkinks.sqlitemagic.migration

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

internal class StructureMetadataTest {
  @Test
  fun `legacy structures infer foreign key configuration and retain no view SQL`() {
    val cases = mapOf(
      "CREATE TABLE books(id INTEGER)" to false,
      "CREATE TABLE books(id INTEGER, author INTEGER REFERENCES authors(id) ON DELETE CASCADE)" to true,
      "CREATE TABLE books(id INTEGER, author INTEGER REFERENCES authors(id))" to true
    )
    cases.forEach { (schema, foreignKeysEnabled) ->
      val text = """{"tables":{"books":{"schema":"$schema","columns":[{"onDeleteCascade":true}]}},
        "views":{"titles":{"name":"titles"}},"temporaryTables":{},"unrelatedCompilerDetail":true}"""
      val reference = ReleaseSchemaResource(version = 1, name = "schemas/1.struct")
      val manifest = MigrationManifest(
        formatVersion = 1,
        databaseId = "main",
        releaseVariant = "release",
        currentVersion = 1,
        modules = listOf("main"),
        schemas = listOf(reference),
        steps = emptyList()
      )
      assertThat(
        MigrationMetadataJson.readStructure(
          text = text,
          manifest = manifest,
          reference = reference
        )
      ).isEqualTo(
        ReleaseSchemaSnapshot(
          formatVersion = 1,
          databaseId = "main",
          releaseVariant = "release",
          version = 1,
          modules = listOf("main"),
          configuration = MigrationConfiguration(foreignKeysEnabled = foreignKeysEnabled),
          tableSql = listOf(schema),
          views = emptyList(),
          indexSql = emptyList()
        )
      )
      assertThat(MigrationMetadataJson.structureViewNames(text)).containsExactly("titles")
      val configured = reference.copy(configuration = MigrationConfiguration(foreignKeysEnabled = false))
      assertThat(
        MigrationMetadataJson.readStructure(
          text = text,
          manifest = manifest,
          reference = configured
        ).configuration
      ).isEqualTo(MigrationConfiguration(foreignKeysEnabled = false))
    }
  }

  @Test
  fun `missing SQL malformed types and malformed JSON fail strictly`() {
    val cases = listOf(
      "{\"tables\":{\"books\":{}}}",
      "{\"indices\":{\"books_idx\":{}}}",
      "{\"tables\":{\"books\":{\"schema\":null}}}",
      "{\"tables\":{\"books\":{\"schema\":\"\"}}}",
      "{\"views\":{\"titles\":{}}}",
      "broken"
    )
    val reference = ReleaseSchemaResource(version = 1, name = "schemas/1.struct")
    val manifest = MigrationManifest(
      formatVersion = 1,
      databaseId = "main",
      releaseVariant = "release",
      currentVersion = 1,
      modules = listOf("main"),
      schemas = listOf(reference),
      steps = emptyList()
    )
    cases.forEach { text ->
      assertThrows(text, IllegalArgumentException::class.java) {
        MigrationMetadataJson.readStructure(
          text = text,
          manifest = manifest,
          reference = reference
        )
      }
    }
  }
}
