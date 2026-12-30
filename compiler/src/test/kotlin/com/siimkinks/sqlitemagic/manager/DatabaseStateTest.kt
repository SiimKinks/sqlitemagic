package com.siimkinks.sqlitemagic.manager

import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.CompilerOptions
import com.siimkinks.sqlitemagic.utils.stagingOptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

internal class DatabaseStateTest {
  @TempDir
  lateinit var directory: File

  @Test
  fun `covers the staged schemas of the module and its submodules`() {
    val files = listOf(
      "own/latest.struct",
      "own/latest.version",
      "feature/latest_feature.struct",
      "other/latest.struct"
    )
      .associateWith(directory::resolve)
    files.values.forEach { file ->
      file.parentFile.mkdirs()
      file.writeText("initial")
    }
    val options = CompilerOptions.from(
      stagingOptions(
        structureOutputDirectory = directory.toPath().resolve("own"),
        structureInputDirectories = listOf(directory.toPath().resolve("feature"))
      )
    )
    val initial = databaseState(options)

    val actual = files.filterValues { file ->
      file.writeText("changed")
      val isRead = databaseState(options) != initial
      file.writeText("initial")
      isRead
    }

    assertThat(actual.keys).containsExactly("own/latest.struct", "own/latest.version", "feature/latest_feature.struct")
  }
}
