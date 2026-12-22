package com.siimkinks.sqlitemagic.manager

import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.CompilerOptions
import com.siimkinks.sqlitemagic.utils.debugMigrationOptions
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files

internal class DatabaseStateTest {
  @TempDir
  lateinit var directory: File

  @TestFactory
  fun `covers only the files that the variant reads`() = listOf(
    StateCase(
      name = "debug migrations of a module with staged structures",
      variantOptions = { copy(structureInputDirectories = listOf("$projectDir/staged")) },
      expected = setOf(
        "db/latest.struct",
        "db/latest_debug.version",
        "db/feature.changed",
        "src/debug/assets/1001.sql",
        "staged/latest_feature.struct"
      )
    ),
    StateCase(
      name = "release variant of a module with staged structures",
      variantOptions = {
        copy(
          isDebugVariant = false,
          variantName = "release",
          structureInputDirectories = listOf("$projectDir/staged")
        )
      },
      expected = setOf("staged/latest_feature.struct")
    ),
    StateCase(
      name = "module without staged structures",
      variantOptions = { copy(migrateDebug = false) },
      expected = setOf("db/latest_feature.struct")
    )
  ).map { case ->
    dynamicTest(case.name) {
      val project = Files.createTempDirectory(directory.toPath(), "project").toFile()
      val options = CompilerOptions
        .from(debugMigrationOptions(projectDirectory = project.toPath()))
        .run(case.variantOptions)
      FILES.forEach { path ->
        project
          .resolve(path)
          .apply { parentFile.mkdirs() }
          .writeText("initial")
      }
      val initial = databaseState(options)

      val actual = FILES.filterTo(mutableSetOf()) { path ->
        val file = project.resolve(path)
        check(file.delete())
        val isRead = databaseState(options) != initial
        file.writeText("initial")
        isRead
      }

      assertWithMessage(case.name)
        .that(actual)
        .isEqualTo(case.expected)
    }
  }

  private class StateCase(
    val name: String,
    val variantOptions: CompilerOptions.() -> CompilerOptions,
    val expected: Set<String>
  )

  private companion object {
    val FILES = listOf(
      "db/latest.struct",
      "db/latest_debug.version",
      "db/latest_paid.version",
      "db/latest_feature.struct",
      "db/feature.changed",
      "db/notes.txt",
      "src/debug/assets/1001.sql",
      "src/debug/assets/seed.json",
      "src/release/assets/2.sql",
      "staged/latest_feature.struct"
    )
  }
}
