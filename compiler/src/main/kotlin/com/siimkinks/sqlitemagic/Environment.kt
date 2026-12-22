package com.siimkinks.sqlitemagic

import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.siimkinks.sqlitemagic.GeneratedNames.CLASS_NAME_GENERATED_CLASSES_MANAGER
import com.siimkinks.sqlitemagic.GeneratedNames.CLASS_NAME_MAIN_GENERATED_CLASSES_MANAGER
import com.siimkinks.sqlitemagic.GeneratedNames.PACKAGE_ROOT
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_DB_NAME
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_DB_VERSION
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_DEBUG
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_INCREMENTAL_STATE_DIR
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_LIBRARIES_FINGERPRINT
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_MAIN_MODULE_PATH
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_MIGRATE_DEBUG
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_PROJECT_DIR
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_PUBLIC_EXTENSIONS
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_STRUCTURE_INPUT_DIRS
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_STRUCTURE_OUTPUT_DIR
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_VARIANT_DEBUG
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_VARIANT_NAME
import com.siimkinks.sqlitemagic.dbconfig.DatabaseMetadata
import com.siimkinks.sqlitemagic.dbconfig.SubmoduleDatabaseMetadata
import com.siimkinks.sqlitemagic.element.TypeKey
import com.siimkinks.sqlitemagic.incremental.CapturingCodeGenerator
import com.siimkinks.sqlitemagic.incremental.IncrementalProcessing
import com.siimkinks.sqlitemagic.index.IndexElement
import com.siimkinks.sqlitemagic.index.IndexRoundElement
import com.siimkinks.sqlitemagic.internal.SqliteSchemaKey
import com.siimkinks.sqlitemagic.model.PropertySourceKey
import com.siimkinks.sqlitemagic.model.TableElement
import com.siimkinks.sqlitemagic.model.TableRoundElement
import com.siimkinks.sqlitemagic.model.toPropertySourceKey
import com.siimkinks.sqlitemagic.schema.CollectionObjectValidationRegistry
import com.siimkinks.sqlitemagic.transformer.TransformerElement
import com.siimkinks.sqlitemagic.transformer.TransformerRoundElement
import com.siimkinks.sqlitemagic.transformer.TransformerRoundTypeElement
import com.siimkinks.sqlitemagic.utils.firstCharToUpperCase
import com.siimkinks.sqlitemagic.utils.qualifiedNameOrSimpleName
import com.siimkinks.sqlitemagic.view.ViewElement
import com.siimkinks.sqlitemagic.view.ViewRoundElement
import com.squareup.kotlinpoet.ClassName
import java.io.File

internal class Environment(symbolProcessorEnvironment: SymbolProcessorEnvironment) {
  val codeGenerator = CapturingCodeGenerator(symbolProcessorEnvironment.codeGenerator)
  val logger = symbolProcessorEnvironment.logger
  val options = CompilerOptions.from(symbolProcessorEnvironment.options)
  val incrementalProcessing = IncrementalProcessing(
    options = options,
    codeGenerator = codeGenerator
  )

  var dbMetadata = DatabaseMetadata(dbName = options.dbName, dbVersion = options.dbVersion)
    private set
  var submoduleName: String? = null
    private set
  var submoduleDatabases: List<SubmoduleDatabaseMetadata>? = null
  val transformerElements: Map<TypeKey, TransformerElement>
    field = linkedMapOf()
  val transformerElementsForCurrentRound: Map<TypeKey, TransformerRoundElement>
    field = linkedMapOf()
  val tableElements: Map<TypeKey, TableElement>
    field = linkedMapOf()
  val tableRoundElementsForCurrentRound: Map<TypeKey, TableRoundElement>
    field = linkedMapOf()
  val viewElements: Map<TypeKey, ViewElement>
    field = linkedMapOf()
  val viewRoundElementsForCurrentRound: List<ViewRoundElement>
    field = mutableListOf()
  internal val persistedPropertySourceKeys: Set<PropertySourceKey>
    field = linkedSetOf()
  internal val deferredTableSourceKeys: Set<String>
    field = linkedSetOf()
  internal val deferredViewSourceKeys: Set<String>
    field = linkedSetOf()
  val indexElements: Map<SqliteSchemaKey, IndexElement>
    field = linkedMapOf()
  val indexRoundElementsForCurrentRound: List<IndexRoundElement>
    field = mutableListOf()
  internal val collectionObjectValidationRegistry = CollectionObjectValidationRegistry()
  val isSubmodule get() = !submoduleName.isNullOrEmpty()
  val hasSubmodules get() = !submoduleDatabases.isNullOrEmpty()

  var processingRounds = 0
    private set
  var isProcessingFailed = false

  init {
    if (options.debug) {
      logger.warn("SqliteMagic KSP debug mode enabled")
    }
  }

  fun incrementRound() {
    processingRounds++
    transformerElementsForCurrentRound.clear()
    tableRoundElementsForCurrentRound.clear()
    viewRoundElementsForCurrentRound.clear()
    deferredTableSourceKeys.clear()
    deferredViewSourceKeys.clear()
    indexRoundElementsForCurrentRound.clear()
  }

  fun setDatabaseMetadata(
    dbName: String? = null,
    dbVersion: Int? = null
  ) {
    dbMetadata = dbMetadata.copy(
      dbName = dbName
        .takeUnless(String?::isNullOrEmpty)
        ?: dbMetadata.dbName,
      dbVersion = dbVersion
        ?.takeIf { it >= 0 }
        ?: dbMetadata.dbVersion
    )
  }

  fun setSubmoduleName(name: String) {
    submoduleName = name.firstCharToUpperCase()
  }

  fun addTransformerElement(transformer: TransformerRoundElement) {
    val transformerElement = transformer.toTransformerElement()
    when {
      transformerElements[transformerElement.typeKey] == transformerElement -> return
      else -> {
        transformerElements[transformerElement.typeKey] = transformerElement
        transformerElementsForCurrentRound[transformerElement.typeKey] = transformer
      }
    }
  }

  fun getTransformerFor(type: TransformerRoundTypeElement): TransformerElement? =
    transformerElements[type.typeKey]

  fun addTableElement(roundElement: TableRoundElement) {
    val table = roundElement.table
    val previous = tableElements[table.typeKey]
    persistedPropertySourceKeys.addAll(
      roundElement.sourceProperties
        .values
        .map(KSPropertyDeclaration::toPropertySourceKey)
    )
    when {
      tableElements[table.typeKey] == table -> return
      else -> {
        tableElements[table.typeKey] = table
        tableRoundElementsForCurrentRound[table.typeKey] = roundElement
        collectionObjectValidationRegistry.replaceTable(
          previous = previous,
          replacement = table
        )
      }
    }
  }

  internal fun setDeferredTableSourceKeys(declarations: Collection<KSClassDeclaration>) {
    deferredTableSourceKeys.clear()
    deferredTableSourceKeys.addAll(
      declarations.map(
        KSClassDeclaration::qualifiedNameOrSimpleName
      )
    )
  }

  internal fun setDeferredViewSourceKeys(declarations: Collection<KSClassDeclaration>) {
    deferredViewSourceKeys.clear()
    deferredViewSourceKeys.addAll(
      declarations.map(
        KSClassDeclaration::qualifiedNameOrSimpleName
      )
    )
  }

  fun addViewElement(roundElement: ViewRoundElement) {
    val view = roundElement.view
    val previous = viewElements[view.typeKey]
    when {
      viewElements[view.typeKey] == view -> return
      else -> {
        viewElements[view.typeKey] = view
        viewRoundElementsForCurrentRound += roundElement
        collectionObjectValidationRegistry.replaceView(
          previous = previous,
          replacement = view
        )
      }
    }
  }

  fun addIndexElement(roundElement: IndexRoundElement) {
    val index = roundElement.index
    val key = index.normalizedKey
    when (val existing = indexElements[key]) {
      null -> {
        indexElements[key] = index
        indexRoundElementsForCurrentRound += roundElement
        collectionObjectValidationRegistry.registerIndex(index)
      }
      index -> return
      else -> error("Different index elements share normalized key [$key]")
    }
  }

  fun getGenClassesManagerClassName(
    moduleName: String? = submoduleName
  ) = ClassName(
    PACKAGE_ROOT,
    when {
      moduleName.isNullOrEmpty() -> CLASS_NAME_MAIN_GENERATED_CLASSES_MANAGER
      else -> moduleName + CLASS_NAME_GENERATED_CLASSES_MANAGER
    }
  )
}

internal data class CompilerOptions(
  val debug: Boolean,
  val isDebugVariant: Boolean,
  val dbName: String?,
  val dbVersion: Int?,
  val migrateDebug: Boolean,
  val projectDir: String?,
  val variantName: String?,
  val mainModulePath: String?,
  val structureInputDirectories: List<String> = emptyList(),
  val structureOutputDirectory: String? = null,
  val incrementalStateDirectory: String? = null,
  val librariesFingerprint: String? = null,
  val publicExtensions: Boolean,
) {
  companion object {
    fun from(options: Map<String, String>) = CompilerOptions(
      debug = options[OPTION_DEBUG].toBoolean(),
      isDebugVariant = options[OPTION_VARIANT_DEBUG].toBoolean(),
      dbName = options[OPTION_DB_NAME].takeUnless(String?::isNullOrEmpty),
      dbVersion = options[OPTION_DB_VERSION]
        ?.takeIf(String::isNotEmpty)
        ?.toIntOrNull(),
      migrateDebug = options[OPTION_MIGRATE_DEBUG]
        ?.toBoolean()
        ?: true,
      projectDir = options[OPTION_PROJECT_DIR].takeUnless(String?::isNullOrEmpty),
      variantName = options[OPTION_VARIANT_NAME].takeUnless(String?::isNullOrEmpty),
      mainModulePath = options[OPTION_MAIN_MODULE_PATH].takeUnless(String?::isNullOrEmpty),
      structureInputDirectories = options[OPTION_STRUCTURE_INPUT_DIRS]
        ?.split(File.pathSeparator)
        ?.filter(String::isNotEmpty)
        .orEmpty(),
      structureOutputDirectory = options[OPTION_STRUCTURE_OUTPUT_DIR]
        .takeUnless(String?::isNullOrEmpty),
      incrementalStateDirectory = options[OPTION_INCREMENTAL_STATE_DIR]
        .takeUnless(String?::isNullOrEmpty),
      librariesFingerprint = options[OPTION_LIBRARIES_FINGERPRINT],
      publicExtensions = options[OPTION_PUBLIC_EXTENSIONS].toBoolean(),
    )
  }
}
