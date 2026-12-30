package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.manager.DebugMigrationCoordinator
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.File

private const val SCRIPTS_OBJECT_NAME = "SqliteMagicDatabaseScripts"
private const val LINES_PER_OBJECT = 1000

/** Migrates the debug history to the current schema and generates Kotlin sources containing the migration scripts. */
@DisableCachingByDefault(because = "Reads and updates the debug history of the module")
abstract class EmbedSqliteMagicMigrationScripts : DefaultTask() {
  /** Current schema, which is absent in a submodule. */
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val currentStructure: RegularFileProperty

  /** Variant whose debug history to migrate. */
  @get:Input
  abstract val variantName: Property<String>

  /** Whether to generate debug migrations. */
  @get:Input
  abstract val migrateDebugDatabase: Property<Boolean>

  /** Directory of the module's database history. */
  @get:Internal
  abstract val databaseDirectory: DirectoryProperty

  /** Debug history of the variant, which this task also updates. */
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  val debugHistory: Provider<Directory>
    get() = databaseDirectory.dir(variantName.map { "debug/$it" })

  /** SQL files from the release history. */
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.NAME_ONLY)
  abstract val releaseScripts: ConfigurableFileCollection

  /** Directory reserved for the generated script sources. */
  @get:OutputDirectory
  abstract val outputDirectory: DirectoryProperty

  /** Update the debug history and replace the generated sources with the scripts of both histories. */
  @TaskAction
  fun embed() {
    val directory = outputDirectory.get().asFile
    check(directory.deleteRecursively() && directory.mkdirs()) {
      "Failed to replace the embedded SqliteMagic migration scripts in ${directory.absolutePath}"
    }
    val structureFile = currentStructure
      .get()
      .asFile
      .takeIf(File::isFile)
      ?: return
    val debugHistory = when {
      migrateDebugDatabase.get() -> DebugMigrationCoordinator.migrate(
        databaseDirectory = databaseDirectory.get().asFile,
        variantName = variantName.get(),
        currentStructureFile = structureFile,
        warn = logger::warn
      )
      else -> null
    }
    directory
      .resolve("$SCRIPTS_OBJECT_NAME.kt")
      .writeText(
        migrationScriptsSource(
          debugVersion = debugHistory?.version,
          debugScripts = debugHistory
            ?.scripts
            .orEmpty()
            .map(::embeddedScript),
          releaseScripts = releaseScripts.map(::embeddedScript)
        )
      )
  }
}

private class EmbeddedScript(
  val name: String,
  val lines: List<String>
)

private fun embeddedScript(file: File) = EmbeddedScript(
  name = file.name,
  lines = readUtf8(file)
    .reader()
    .readLines()
)

private fun migrationScriptsSource(
  debugVersion: Int?,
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
  appendLine("internal object $SCRIPTS_OBJECT_NAME {")
  appendLine("  val debugDbVersion: Int? = $debugVersion")
  appendLine()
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
