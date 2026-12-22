package com.siimkinks.sqlitemagic

import com.google.common.truth.Truth.assertThat
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome.SUCCESS
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

private const val KSP_TASK = ":migration-consumer:kspDebugKotlin"

internal class IncrementalProcessingConsumerIntegrationTest {
  @TempDir
  lateinit var temporaryDirectory: Path

  @Test
  fun `reuses generated code until a source or a library changes`() {
    val repository = findRepository()
    val original = repository.resolve("sqlitemagic-tests")
    val project = temporaryDirectory
      .resolve("consumer")
      .toFile()
    copyConsumer(
      source = original,
      destination = project
    )
    configureSdk(
      repository = repository,
      original = original,
      project = project
    )
    val application = project.resolve("migration-consumer")
    val sources = application.resolve("src/main/kotlin/com/siimkinks/sqlitemagic")
    val sharedConstant = project.resolve(
      "migration-consumer-feature/src/main/kotlin/com/siimkinks/sqlitemagic/migrationfeature/SharedLabel.kt"
    )
    sharedConstant.writeText(sharedConstant(value = "first_label"))
    sources
      .resolve("Labelled.kt")
      .writeText(
        """
          package com.siimkinks.sqlitemagic

          import com.siimkinks.sqlitemagic.annotation.Column
          import com.siimkinks.sqlitemagic.annotation.Id
          import com.siimkinks.sqlitemagic.annotation.Table
          import com.siimkinks.sqlitemagic.migrationfeature.SHARED_LABEL

          @Table
          data class Labelled(@Id val id: Long, @Column(SHARED_LABEL) val label: String)
        """.trimIndent()
      )
    val state = application.resolve("build/kspCaches/debug/sqlitemagic/state.json")
    val adapter = application.resolve(
      "build/generated/ksp/debug/kotlin/com/siimkinks/sqlitemagic/SqliteMagic_Labelled_Adapter.kt"
    )

    process(project)
    val initialState = state.lastModified() to state.readText()
    assertThat(adapter.readText()).contains("first_label")

    sources
      .resolve("Unrelated.kt")
      .writeText("package com.siimkinks.sqlitemagic\n\nclass Unrelated")
    process(project)
    assertThat(state.lastModified() to state.readText()).isEqualTo(initialState)
    assertThat(adapter.readText()).contains("first_label")

    sharedConstant.writeText(sharedConstant(value = "second_label"))
    process(project)
    assertThat(adapter.readText()).contains("second_label")
  }

  private fun process(project: File) {
    val result = GradleRunner
      .create()
      .withProjectDir(project)
      .withArguments(KSP_TASK, "--configuration-cache", "--console=plain", "--stacktrace")
      .forwardOutput()
      .build()
    assertThat(result.task(KSP_TASK)?.outcome).isEqualTo(SUCCESS)
  }

  private fun sharedConstant(value: String) = """
    package com.siimkinks.sqlitemagic.migrationfeature

    const val SHARED_LABEL = "$value"
  """.trimIndent()
}
