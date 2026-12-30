package com.siimkinks.sqlitemagic.incremental

import com.google.common.truth.Truth.assertWithMessage
import com.google.devtools.ksp.impl.KotlinSymbolProcessing
import com.google.devtools.ksp.impl.KotlinSymbolProcessing.ExitCode
import com.google.devtools.ksp.processing.KSPJvmConfig
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSNode
import com.siimkinks.sqlitemagic.Environment
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_INCREMENTAL_STATE_DIR
import org.intellij.lang.annotations.Language
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

private val CONSUMER_LIBRARIES = listOf("/annotations/", "/runtime/", "/androidx.sqlite/", "/kotlin-stdlib/")

internal class IncrementalModule(
  private val directory: File,
  private val options: Map<String, String> = emptyMap(),
  private val classpaths: List<File> = emptyList(),
  private val otherProcessors: List<SymbolProcessorProvider> = emptyList()
) {
  private val sourceDirectory = directory.resolve("src")
  private val processedTexts = sortedMapOf<String, String>()
  private val texts = sortedMapOf<String, String>()
  private var fullRuns = 0

  fun write(
    path: String,
    @Language("kotlin") contents: String
  ) = apply { texts[path] = contents.trimIndent() }

  fun delete(path: String) = apply { checkNotNull(texts.remove(path)) }

  fun runIncrementally(): IncrementalRun {
    val removed = (processedTexts.keys - texts.keys).map(sourceDirectory::resolve)
    val modified = texts
      .filter { (path, text) -> processedTexts[path] != text }
      .map { (path, text) -> sourceDirectory.resolve(path).apply { writeSource(text) } }
    removed.forEach { check(it.delete()) }
    processedTexts.clear()
    processedTexts.putAll(texts)
    return run(
      name = "incremental",
      modified = modified,
      removed = removed
    )
  }

  fun runFully() = run(
    name = "full${fullRuns++}",
    modified = emptyList(),
    removed = emptyList()
  )

  private fun run(
    name: String,
    modified: List<File>,
    removed: List<File>
  ): IncrementalRun {
    val output = directory.resolve("$name/generated")
    val caches = directory.resolve("$name/caches")
    val state = caches.resolve("sqlitemagic")
    output.deleteRecursively()
    lateinit var environment: Environment
    val logger = CollectingLogger()
    val config = KSPJvmConfig.Builder().apply {
      moduleName = "test"
      sourceRoots = listOf(sourceDirectory)
      libraries = System
        .getProperty("java.class.path")
        .split(File.pathSeparator)
        .map(::File)
        .filter { file -> CONSUMER_LIBRARIES.any { it in file.path } } + classpaths
      projectBaseDir = directory
      outputBaseDir = output
      cachesDir = caches
      classOutputDir = output.resolve("classes")
      kotlinOutputDir = output.resolve("kotlin")
      javaOutputDir = output.resolve("java")
      resourceOutputDir = output.resolve("resources")
      incremental = true
      modifiedSources = modified
      removedSources = removed
      languageVersion = "2.4"
      apiVersion = "2.4"
      jdkHome = File(System.getProperty("java.home"))
      jvmTarget = "17"
      processorOptions = options + (OPTION_INCREMENTAL_STATE_DIR to state.path)
    }.build()
    val exitCode = KotlinSymbolProcessing(
      kspConfig = config,
      symbolProcessorProviders = listOf(
        SymbolProcessorProvider { symbolProcessorEnvironment: SymbolProcessorEnvironment ->
          SqliteMagicSymbolProcessor(
            symbolProcessorEnvironment = symbolProcessorEnvironment,
            hasOtherProcessors = otherProcessors::isNotEmpty
          ).also {
            environment = it.environment
            symbolProcessorEnvironment.registerProcessorForNewFeatures(it)
          }
        }
      ) + otherProcessors,
      logger = logger
    ).execute()
    assertWithMessage(logger.messages.joinToString("\n"))
      .that(exitCode)
      .isEqualTo(ExitCode.OK)
    return IncrementalRun(
      sources = output
        .walk()
        .filter(File::isFile)
        .associate { it.name to it.readText() }
        .toSortedMap(),
      state = IncrementalStateStore(state).read(),
      collectedTables = environment.tableElements
        .values
        .mapTo(sortedSetOf()) { it.tableName }
    )
  }

  private fun File.writeSource(text: String) {
    parentFile.mkdirs()
    writeText(text)
  }
}

internal data class IncrementalRun(
  val sources: Map<String, String>,
  val state: IncrementalState?,
  val collectedTables: Set<String>
) {
  val detachedUnits
    get() = state
      ?.units
      .orEmpty()
      .filterValues(GeneratedUnit::isDetached)
      .keys

  fun comparableState() = state?.copy(
    externalState = "",
    units = state.units.mapValues { (_, unit) ->
      unit.copy(
        sources = unit.sources.mapTo(sortedSetOf()) { it.substringAfter("/generated/") },
        isDetached = false
      )
    }
  )
}

private class CollectingLogger : KSPLogger {
  val messages = mutableListOf<String>()

  override fun logging(message: String, symbol: KSNode?) = Unit

  override fun info(message: String, symbol: KSNode?) = Unit

  override fun warn(message: String, symbol: KSNode?) {
    messages += "w: $message"
  }

  override fun error(message: String, symbol: KSNode?) {
    messages += "e: $message"
  }

  override fun exception(e: Throwable) {
    messages += StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
  }
}
