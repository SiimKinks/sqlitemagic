package com.siimkinks.sqlitemagic.incremental

import com.google.devtools.ksp.containingFile
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.siimkinks.sqlitemagic.AnnotationNames.COLUMN_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.DATABASE_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.DB_VALUE_TO_OBJECT_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.FOREIGN_KEY_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.FULL_TEXT_INDEX_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.INDEX_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.OBJECT_TO_DB_VALUE_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.SUBMODULE_DATABASE_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.TABLE_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.VIEW_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.VIEW_QUERY_ANNOTATION
import com.siimkinks.sqlitemagic.CompilerOptions
import com.siimkinks.sqlitemagic.Const.GENERATION_COMMENT
import com.siimkinks.sqlitemagic.manager.databaseState
import com.siimkinks.sqlitemagic.transformer.hasGeneratedTransformerDescriptor
import java.io.File

private val PROCESSED_ANNOTATIONS = listOf(
  DATABASE_ANNOTATION,
  SUBMODULE_DATABASE_ANNOTATION,
  OBJECT_TO_DB_VALUE_ANNOTATION,
  DB_VALUE_TO_OBJECT_ANNOTATION,
  TABLE_ANNOTATION,
  FOREIGN_KEY_ANNOTATION,
  FULL_TEXT_INDEX_ANNOTATION,
  VIEW_ANNOTATION,
  VIEW_QUERY_ANNOTATION,
  INDEX_ANNOTATION,
  COLUMN_ANNOTATION
)

internal class IncrementalProcessing(
  private val options: CompilerOptions,
  private val codeGenerator: CapturingCodeGenerator
) {
  private val store = options.incrementalStateDirectory
    ?.let(::File)
    ?.let(::IncrementalStateStore)
  private val previous by lazy { store?.read() }
  val isIncremental get() = previous != null

  private val generatedSources = hashSetOf<String>()
  private var cleanSources = emptyMap<String, String>()
  private var exposesCleanUnits = false
  private var isStarted = false
  private var isReusing = false
  private var isManagerReusable = true

  private val sources = sortedMapOf<String, String>()
  private val transformerDescriptors = sortedMapOf<String, Boolean>()
  private val units = linkedMapOf<String, GeneratedUnit>()
  private val writtenFiles = hashMapOf<String, String>()
  private var manager: GeneratedFile? = null

  fun startRound(resolver: Resolver): Resolver? {
    if (store == null) {
      return SourceOrderedResolver(
        delegate = resolver,
        cleanFiles = emptyList(),
        generatedSources = generatedSources
      )
    }
    val isFirstRound = !isStarted
    isStarted = true
    val cleanFiles = when {
      isFirstRound -> start(resolver)
      else -> {
        resolver
          .getNewFiles()
          .filterNot(codeGenerator::isOwnOutput)
          .mapTo(generatedSources, KSFile::filePath)
        when {
          isReusing -> resolver.findSources(cleanSources)
          else -> emptyList()
        }
      }
    }
    if (isFirstRound || isReusing) {
      isReusing = resolver.annotatedSources().none() &&
          (isReusing || isPreviousOutputCurrent(resolver))
    }
    if (isReusing) {
      if (isFirstRound) {
        writeReusedUnits(
          units = checkNotNull(previous).units,
          cleanFiles = cleanFiles
        )
      }
      return null
    }
    val stepResolver = SourceOrderedResolver(
      delegate = resolver,
      cleanFiles = cleanFiles,
      generatedSources = generatedSources
    )
    stepResolver
      .annotatedSources()
      .forEach(::track)
    return stepResolver
  }

  fun onSymbolsDeferred(resolver: Resolver) {
    if (exposesCleanUnits) return
    exposesCleanUnits = true
    writeReusedUnits(
      units = units,
      cleanFiles = resolver.findSources(cleanSources)
    )
  }

  fun hasGeneratedDescriptor(
    resolver: Resolver,
    selectorName: String
  ) = resolver
    .hasGeneratedTransformerDescriptor(selectorName)
    .also { transformerDescriptors.putIfAbsent(selectorName, it) }

  fun writeUnit(
    key: String,
    sources: Collection<KSFile>,
    originatingFiles: Collection<KSFile>,
    content: () -> Iterable<String>,
    generate: () -> Unit
  ) {
    if (store == null) return generate()
    sources.forEach(::track)
    originatingFiles.forEach(::track)
    val fingerprint = fingerprintOf(content())
    val previousUnit = previous?.units?.get(key)
    val isClean = sources.all { it.filePath in cleanSources }
    val isUnchanged = previousUnit?.fingerprint == fingerprint
    val files = when {
      previousUnit != null && isUnchanged -> previousUnit.files
      else -> codeGenerator.capture(generate)
    }
    val isDetached = isClean && (!isUnchanged || previousUnit.isDetached)
    units[key] = GeneratedUnit(
      sources = sources.mapTo(sortedSetOf(), KSFile::filePath),
      fingerprint = fingerprint,
      files = files,
      isDetached = isDetached
    )
    if (!isClean || isDetached || exposesCleanUnits) {
      write(
        files = files,
        sources = sources.takeUnless { isDetached }
      )
    }
  }

  fun writeManager(
    isReusable: Boolean,
    generate: () -> Unit
  ) {
    if (store == null) return generate()
    isManagerReusable = isReusable
    codeGenerator
      .capture(generate)
      .single()
      .let(::writeManager)
  }

  fun managerSources(
    resolver: Resolver,
    annotatedFiles: List<KSFile>
  ): List<KSFile> = when {
    store == null -> annotatedFiles
    else -> resolver
      .getAllFiles()
      .filter { it.filePath in generatedSources && it.filePath in sources }
      .toList()
  }

  fun finish(finishSteps: () -> Boolean) {
    val previousManager = previous?.manager
    when {
      isReusing && previousManager != null -> writeManager(previousManager)
      finishSteps() && store != null -> {
        replaceAbandonedFiles()
        save(store)
      }
    }
  }

  private fun start(resolver: Resolver): List<KSFile> {
    val changedSources = resolver
      .getAllFiles()
      .mapTo(hashSetOf(), KSFile::filePath)
    val cleanCandidates = previous
      ?.sources
      .orEmpty()
      .filterKeys { it !in changedSources }
    val cleanFiles = resolver.findSources(cleanCandidates)
    val cleanPaths = cleanFiles.mapTo(hashSetOf(), KSFile::filePath)
    cleanSources = cleanCandidates.filterKeys(cleanPaths::contains)
    return cleanFiles
  }

  private fun isPreviousOutputCurrent(resolver: Resolver): Boolean {
    val state = previous ?: return false
    return state.isReusable &&
        state.sources.keys.all(cleanSources::containsKey) &&
        state.transformerDescriptors.all { (selectorName, isGenerated) ->
          resolver.hasGeneratedTransformerDescriptor(selectorName) == isGenerated
        } &&
        state.externalState == externalState(options)
  }

  private fun writeReusedUnits(
    units: Map<String, GeneratedUnit>,
    cleanFiles: List<KSFile>
  ) {
    val filesByPath = cleanFiles.associateBy(KSFile::filePath)
    units
      .values
      .filter { it.isDetached || exposesCleanUnits }
      .forEach { unit ->
        write(
          files = unit.files,
          sources = unit.sources
            .mapNotNull(filesByPath::get)
            .takeUnless { unit.isDetached }
        )
      }
  }

  private fun writeManager(file: GeneratedFile) {
    manager = file
    write(
      files = listOf(file),
      sources = null
    )
  }

  private fun write(
    files: List<GeneratedFile>,
    sources: Collection<KSFile>?
  ) {
    val dependencies = Dependencies(
      aggregating = sources == null,
      sources = sources
        .orEmpty()
        .toTypedArray()
    )
    files
      .filter { writtenFiles.put(it.name, it.text) != it.text }
      .forEach { file ->
        codeGenerator.write(
          file = file,
          dependencies = dependencies
        )
      }
  }

  private fun replaceAbandonedFiles() {
    val currentFiles = units.values.flatMapTo(hashSetOf()) { unit -> unit.files.map(GeneratedFile::name) }
    val abandonedFiles = previous
      ?.units
      ?.values
      .orEmpty()
      .asSequence()
      .filter { unit -> unit.sources.any(cleanSources::containsKey) }
      .flatMap(GeneratedUnit::files)
      .map(GeneratedFile::name)
      .filterNot(currentFiles::contains)
      .map { name ->
        GeneratedFile(
          name = name,
          text = "// $GENERATION_COMMENT\n"
        )
      }
      .toList()
    write(
      files = abandonedFiles,
      sources = null
    )
  }

  private fun save(store: IncrementalStateStore) {
    val writtenSources = sources.filterKeys { it !in generatedSources }
    when (val currentManager = manager) {
      null -> store.clear()
      else -> store.write(
        IncrementalState(
          externalState = externalState(options),
          sources = writtenSources,
          isReusable = isManagerReusable && writtenSources.size == sources.size,
          transformerDescriptors = transformerDescriptors,
          units = units,
          manager = currentManager
        )
      )
    }
  }

  private fun track(file: KSFile) {
    file
      .declarationName()
      ?.let { sources[file.filePath] = it }
  }
}

private fun Resolver.annotatedSources() = PROCESSED_ANNOTATIONS
  .asSequence()
  .flatMap(::getSymbolsWithAnnotation)
  .mapNotNull(KSAnnotated::containingFile)
  .distinctBy(KSFile::filePath)

private fun KSFile.declarationName() = declarations
  .filter { it is KSClassDeclaration || it is KSFunctionDeclaration }
  .firstNotNullOfOrNull(KSDeclaration::qualifiedName)
  ?.asString()

private fun Resolver.findSources(sources: Map<String, String>) = sources.mapNotNull { (path, declarationName) ->
  val name = getKSNameFromString(declarationName)
  sequence {
    yield(getClassDeclarationByName(name))
    yieldAll(
      getFunctionDeclarationsByName(
        name = name,
        includeTopLevel = true
      )
    )
  }
    .mapNotNull { it?.containingFile }
    .firstOrNull { it.filePath == path }
}

private fun externalState(options: CompilerOptions) = fingerprintOf(
  listOf(options.toString()) + databaseState(options)
)
