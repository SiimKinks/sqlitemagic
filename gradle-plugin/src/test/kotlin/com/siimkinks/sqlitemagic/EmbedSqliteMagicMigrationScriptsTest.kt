package com.siimkinks.sqlitemagic

import com.google.common.truth.Truth.assertThat
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

internal class EmbedSqliteMagicMigrationScriptsTest {
  @TempDir
  lateinit var directory: File

  @Test
  fun `embeds debug and release scripts line by line`() {
    val output = directory.resolve("output")
    output.mkdirs()
    output
      .resolve("StaleScripts.kt")
      .writeText("stale")
    mapOf(
      "latest.struct" to "{}",
      "db/debug/debug/latest.struct" to "{}",
      "db/debug/debug/latest.version" to "1001",
      "db/debug/debug/1001.sql" to
          "ALTER TABLE \"note\" ADD COLUMN \"price\" TEXT DEFAULT '$5 \\ \t'\r\n-- done\r\n",
      "db/migrations/2.sql" to "",
      "db/migrations/3.sql" to (1..1001).joinToString(separator = "\n") { "DELETE FROM note WHERE id = $it" }
    ).forEach { (path, text) ->
      directory
        .resolve(path)
        .apply { parentFile.mkdirs() }
        .writeText(text)
    }

    embeddingTask(output).embed()

    val firstPart = (1..1000).joinToString(separator = "\n") {
      """      lines.add("DELETE FROM note WHERE id = $it")"""
    }
    assertThat(
      output
        .listFiles()
        .orEmpty()
        .associate { it.name to it.readText() }
    ).isEqualTo(
      mapOf(
        "SqliteMagicDatabaseScripts.kt" to $$"""
package com.siimkinks.sqlitemagic

internal object SqliteMagicDatabaseScripts {
  val debugDbVersion: Int? = 1001

  fun migrationScript(name: String, isDebug: Boolean): List<String>? = when {
    isDebug -> when (name) {
      "1001.sql" -> buildList(2) {
        Debug0Part0.appendTo(this)
      }
      else -> null
    }
    else -> when (name) {
      "2.sql" -> emptyList()
      "3.sql" -> buildList(1001) {
        Release1Part0.appendTo(this)
        Release1Part1.appendTo(this)
      }
      else -> null
    }
  }

  private object Debug0Part0 {
    fun appendTo(lines: MutableList<String>) {
      lines.add("ALTER TABLE \"note\" ADD COLUMN \"price\" TEXT DEFAULT '\$5 \\ \t'")
      lines.add("-- done")
    }
  }

  private object Release1Part0 {
    fun appendTo(lines: MutableList<String>) {
$$firstPart
    }
  }

  private object Release1Part1 {
    fun appendTo(lines: MutableList<String>) {
      lines.add("DELETE FROM note WHERE id = 1001")
    }
  }
}
""".trimStart()
      )
    )
  }

  @Test
  fun `leaves the debug history alone without debug migrations`() {
    val output = directory.resolve("output")
    directory
      .resolve("latest.struct")
      .writeText("{}")

    embeddingTask(output)
      .apply { migrateDebugDatabase.set(false) }
      .embed()

    assertThat(output.resolve("SqliteMagicDatabaseScripts.kt").readText())
      .contains("val debugDbVersion: Int? = null")
    assertThat(directory.resolve("db").exists()).isFalse()
  }

  @Test
  fun `generates nothing in a submodule`() {
    val output = directory.resolve("output")

    embeddingTask(output).embed()

    assertThat(output.list()).isEmpty()
    assertThat(directory.resolve("db").exists()).isFalse()
  }

  private fun embeddingTask(output: File) = ProjectBuilder
    .builder()
    .build()
    .tasks
    .register("embed", EmbedSqliteMagicMigrationScripts::class.java)
    .get()
    .apply {
      currentStructure.set(directory.resolve("latest.struct"))
      variantName.set("debug")
      migrateDebugDatabase.set(true)
      databaseDirectory.set(directory.resolve("db"))
      releaseScripts.from(directory.resolve("db/migrations").listFiles().orEmpty())
      outputDirectory.set(output)
    }
}
