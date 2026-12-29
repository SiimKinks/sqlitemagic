package com.siimkinks.sqlitemagic

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

private const val LINES_PER_OBJECT = 1000

/** Generates Kotlin sources containing the migration scripts of a shared database. */
@CacheableTask
abstract class EmbedSqliteMagicMigrationScripts : DefaultTask() {
  /** Generated database names without the file extension, empty in a submodule. */
  @get:Input
  abstract val generatedDatabases: ListProperty<String>

  /** SQL files from the debug history. */
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.NAME_ONLY)
  abstract val debugScripts: ConfigurableFileCollection

  /** SQL files from the release history. */
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.NAME_ONLY)
  abstract val releaseScripts: ConfigurableFileCollection

  /** Directory reserved for the generated script sources. */
  @get:OutputDirectory
  abstract val outputDirectory: DirectoryProperty

  /** Replace the generated sources with the scripts in the current debug and release histories. */
  @TaskAction
  fun embed() {
    val directory = outputDirectory.get().asFile
    check(directory.deleteRecursively() && directory.mkdirs()) {
      "Failed to replace the embedded SqliteMagic migration scripts in ${directory.absolutePath}"
    }
    generatedDatabases.get().forEach { database ->
      val objectName = "${database}Scripts"
      directory
        .resolve("$objectName.kt")
        .writeText(
          migrationScriptsSource(
            objectName = objectName,
            debugScripts = debugScripts.map(::embeddedScript),
            releaseScripts = releaseScripts.map(::embeddedScript)
          )
        )
    }
  }
}

internal class EmbeddedScript(
  val name: String,
  val lines: List<String>
)

private fun embeddedScript(file: File) = EmbeddedScript(
  name = file.name,
  lines = readUtf8(file)
    .reader()
    .readLines()
)

internal fun migrationScriptsSource(
  objectName: String,
  debugScripts: List<EmbeddedScript>,
  releaseScripts: List<EmbeddedScript>
) = buildString {
  val debugObjects = scriptObjects(
    prefix = "Debug",
    scripts = debugScripts
  )
  val releaseObjects = scriptObjects(
    prefix = "Release",
    scripts = releaseScripts
  )
  appendLine("package com.siimkinks.sqlitemagic")
  appendLine()
  appendLine("internal object $objectName {")
  appendLine("  fun migrationScript(name: String, isDebug: Boolean): List<String>? = when {")
  appendSelection(
    condition = "isDebug",
    objects = debugObjects
  )
  appendSelection(
    condition = "else",
    objects = releaseObjects
  )
  appendLine("  }")
  (debugObjects + releaseObjects)
    .values
    .flatten()
    .forEach(::appendScriptObject)
  appendLine("}")
}

private class ScriptObject(
  val name: String,
  val lines: List<String>
)

private fun scriptObjects(
  prefix: String,
  scripts: List<EmbeddedScript>
) = scripts
  .sortedBy(EmbeddedScript::name)
  .withIndex()
  .associate { (scriptIndex, script) ->
    script.name to script
      .lines
      .chunked(LINES_PER_OBJECT)
      .mapIndexed { index, lines ->
        ScriptObject(
          name = "$prefix${scriptIndex}Part$index",
          lines = lines
        )
      }
  }

private fun StringBuilder.appendSelection(
  condition: String,
  objects: Map<String, List<ScriptObject>>
) {
  appendLine("    $condition -> when (name) {")
  objects.forEach { (name, parts) ->
    append("      ${kotlinLiteral(name)} -> ")
    when {
      parts.isEmpty() -> appendLine("emptyList()")
      else -> {
        appendLine("buildList(${parts.sumOf { it.lines.size }}) {")
        parts.forEach { appendLine("        ${it.name}.appendTo(this)") }
        appendLine("      }")
      }
    }
  }
  appendLine("      else -> null")
  appendLine("    }")
}

private fun StringBuilder.appendScriptObject(scriptObject: ScriptObject) {
  appendLine()
  appendLine("  private object ${scriptObject.name} {")
  appendLine("    fun appendTo(lines: MutableList<String>) {")
  scriptObject.lines.forEach { appendLine("      lines.add(${kotlinLiteral(it)})") }
  appendLine("    }")
  appendLine("  }")
}
