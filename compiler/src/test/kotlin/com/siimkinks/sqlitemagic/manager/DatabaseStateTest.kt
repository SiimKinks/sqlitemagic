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
        "db/latest-debug.struct",
        "db/latest_debug.version",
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
      name = "submodule",
      variantOptions = {
        copy(
          migrateDebug = false,
          structureOutputDirectory = "$projectDir/staged"
        )
      },
      expected = setOf("staged/latest_feature.struct")
    ),
    StateCase(
      name = "shared module",
      variantOptions = {
        copy(
          isDebugVariant = false,
          variantName = "shared",
          isShared = true,
          structureInputDirectories = listOf("$projectDir/staged")
        )
      },
      expected = setOf(
        "db/latest-shared.struct",
        "db/latest_shared.version",
        "db/debug/1001.sql",
        "staged/latest_feature.struct"
      )
    ),
    StateCase(
      name = "module without staged structures",
      variantOptions = { copy(migrateDebug = false) },
      expected = emptySet()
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
      "db/latest-debug.struct",
      "db/latest-shared.struct",
      "db/latest_debug.version",
      "db/latest_shared.version",
      "db/latest_feature.struct",
      "db/notes.txt",
      "db/debug/1001.sql",
      "db/migrations/2.sql",
      "src/debug/assets/1001.sql",
      "src/debug/assets/seed.json",
      "src/release/assets/2.sql",
      "staged/latest_feature.struct"
    )
  }
}
