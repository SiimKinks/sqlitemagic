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
    val scripts = mapOf(
      "debug/1001.sql" to "ALTER TABLE \"note\" ADD COLUMN \"price\" TEXT DEFAULT '$5 \\ \t'\r\n-- done\r\n",
      "release/2.sql" to "",
      "release/3.sql" to (1..1001).joinToString(separator = "\n") { "DELETE FROM note WHERE id = $it" }
    )
      .map { (path, text) ->
        directory
          .resolve(path)
          .apply { parentFile.mkdirs() }
          .apply { writeText(text) }
      }
    val task = ProjectBuilder
      .builder()
      .build()
      .tasks
      .register("embed", EmbedSqliteMagicMigrationScripts::class.java)
      .get()
      .apply {
        generatedDatabases.set(listOf("SqliteMagicDatabase"))
        debugScripts.from(scripts.take(1))
        releaseScripts.from(scripts.drop(1))
        outputDirectory.set(output)
      }

    task.embed()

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
}
