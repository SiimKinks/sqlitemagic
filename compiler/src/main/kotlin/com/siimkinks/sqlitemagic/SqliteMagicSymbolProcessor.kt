package com.siimkinks.sqlitemagic

import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.symbol.KSAnnotated
import com.siimkinks.sqlitemagic.dbconfig.DatabaseConfigurationCollectionStep
import com.siimkinks.sqlitemagic.incremental.hasOtherProcessors
import com.siimkinks.sqlitemagic.index.IndexCollectionStep
import com.siimkinks.sqlitemagic.manager.GenClassesManagerStep
import com.siimkinks.sqlitemagic.model.ModelCodeGenerationStep
import com.siimkinks.sqlitemagic.model.ModelCollectionStep
import com.siimkinks.sqlitemagic.processing.ProcessingStep
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult.Continue
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult.Deferred
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult.Failed
import com.siimkinks.sqlitemagic.transformer.DefaultTransformerCollectionStep
import com.siimkinks.sqlitemagic.transformer.TransformerCodeGenerationStep
import com.siimkinks.sqlitemagic.transformer.TransformerCollectionStep
import com.siimkinks.sqlitemagic.view.ViewCodeGenerationStep
import com.siimkinks.sqlitemagic.view.ViewCollectionStep

internal class SqliteMagicSymbolProcessor(
  symbolProcessorEnvironment: SymbolProcessorEnvironment,
  private val hasOtherProcessors: () -> Boolean =
    SqliteMagicSymbolProcessor::class.java.classLoader::hasOtherProcessors,
  processingStepsProvider: (Environment) -> List<ProcessingStep> = { env ->
    listOf(
      DefaultTransformerCollectionStep(env),
      DatabaseConfigurationCollectionStep(env),
      TransformerCollectionStep(env),
      TransformerCodeGenerationStep(env),
      ModelCollectionStep(env),
      ModelCodeGenerationStep(env),
      ViewCollectionStep(env),
      ViewCodeGenerationStep(env),
      IndexCollectionStep(env),
      GenClassesManagerStep(env),
    )
  }
) : SymbolProcessor {
  val environment = Environment(symbolProcessorEnvironment)
  private val processingSteps = processingStepsProvider(environment)
  private var deferredSymbols = emptyList<KSAnnotated>()

  override fun process(resolver: Resolver): List<KSAnnotated> {
    if (environment.isProcessingFailed) {
      return emptyList()
    }
    val hasOnlyOwnOutput = environment.processingRounds > 0 &&
        deferredSymbols.isEmpty() &&
        resolver.getNewFiles().all(environment.codeGenerator::isOwnOutput)
    if (hasOnlyOwnOutput) return emptyList()
    environment.incrementRound()
    val stepResolver = environment.incrementalProcessing.startRound(resolver) ?: return emptyList()

    val roundDeferredSymbols = mutableListOf<KSAnnotated>()
    for (processingStep in processingSteps) {
      when (val result = processingStep.process(stepResolver)) {
        Continue -> continue
        is Deferred -> roundDeferredSymbols += result.symbols
        Failed -> {
          environment.isProcessingFailed = true
          return emptyList()
        }
      }
    }
    deferredSymbols = roundDeferredSymbols
    if (deferredSymbols.isNotEmpty()) environment.incrementalProcessing.onSymbolsDeferred(resolver)
    return deferredSymbols
  }

  override fun finish() {
    if (environment.isProcessingFailed) return
    val missesGeneratedTypes = deferredSymbols.isNotEmpty() &&
        environment.incrementalProcessing.isIncremental &&
        hasOtherProcessors()
    if (missesGeneratedTypes) {
      environment.isProcessingFailed = true
      environment.logger.error(
        "Cannot resolve every type used by ${deferredSymbols.joinToString()}. Check for a misspelled or missing " +
            "type or import first. If another KSP processor generates the type, build again: incremental processing " +
            "cannot see it, but the next build processes the whole module."
      )
      return
    }
    environment.incrementalProcessing.finish(::finishSteps)
  }

  private fun finishSteps(): Boolean {
    environment.isProcessingFailed = processingSteps.any { it.finish() != Continue }
    return !environment.isProcessingFailed
  }

  companion object {
    const val OPTION_DEBUG = "sqlitemagic.ksp.debug"
    const val OPTION_VARIANT_DEBUG = "sqlitemagic.variant.debug"
    const val OPTION_DB_NAME = "sqlitemagic.db.name"
    const val OPTION_DB_VERSION = "sqlitemagic.db.version"
    const val OPTION_INCREMENTAL_STATE_DIR = "sqlitemagic.incremental.state.dir"
    const val OPTION_LIBRARIES_FINGERPRINT = "sqlitemagic.libraries.fingerprint"
    const val OPTION_MAIN_MODULE_PATH = "sqlitemagic.main.module.path"
    const val OPTION_MIGRATE_DEBUG = "sqlitemagic.migrate.debug"
    const val OPTION_PROJECT_DIR = "sqlitemagic.project.dir"
    const val OPTION_PUBLIC_EXTENSIONS = "sqlitemagic.kotlin.public.extensions"
    const val OPTION_STRUCTURE_INPUT_DIRS = "sqlitemagic.structure.input.dirs"
    const val OPTION_STRUCTURE_OUTPUT_DIR = "sqlitemagic.structure.output.dir"
    const val OPTION_VARIANT_NAME = "sqlitemagic.variant.name"
  }
}
