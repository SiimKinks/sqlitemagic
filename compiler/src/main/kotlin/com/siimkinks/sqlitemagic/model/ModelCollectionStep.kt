package com.siimkinks.sqlitemagic.model

import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.siimkinks.sqlitemagic.AnnotationNames.FOREIGN_KEY_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.FULL_TEXT_INDEX_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.TABLE_ANNOTATION
import com.siimkinks.sqlitemagic.Environment
import com.siimkinks.sqlitemagic.annotation.Table
import com.siimkinks.sqlitemagic.processing.ProcessingStep
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult.Continue
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult.Deferred
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult.Failed
import com.siimkinks.sqlitemagic.utils.ConsumedAnnotations
import com.siimkinks.sqlitemagic.utils.displayName
import com.siimkinks.sqlitemagic.utils.validateConsumedAnnotations
import com.siimkinks.sqlitemagic.utils.validateModelMembers

internal class ModelCollectionStep(
  private val environment: Environment
) : ProcessingStep {
  override fun process(resolver: Resolver): ProcessingStepResult {
    val annotations = ConsumedAnnotations()
    val symbols = resolver.getSymbolsWithAnnotation(TABLE_ANNOTATION)
    val (valid, deferred) = symbols.partition { it.validateTable(annotations) }
    val declarations = valid.filterIsInstance<KSClassDeclaration>()
    environment.setDeferredTableSourceKeys(
      deferred.filterIsInstance<KSClassDeclaration>()
    )
    val hasMisplacedFullTextIndexes = resolver
      .getSymbolsWithAnnotation(FULL_TEXT_INDEX_ANNOTATION)
      .filterNot { it is KSClassDeclaration && annotations.has<Table>(it) }
      .onEach { reportMisplacedAnnotation(annotation = "@FullTextIndex", symbol = it) }
      .count() > 0
    val hasMisplacedForeignKeys = resolver
      .getSymbolsWithAnnotation(FOREIGN_KEY_ANNOTATION)
      .filterIsInstance<KSClassDeclaration>()
      .filterNot { annotations.has<Table>(it) }
      .onEach { reportMisplacedAnnotation(annotation = "@ForeignKey", symbol = it) }
      .count() > 0
    val isCollectionSuccessful = ModelCollector(
      environment = environment,
      resolver = resolver,
      annotations = annotations
    ).collect(declarations)
    return when {
      hasMisplacedFullTextIndexes || hasMisplacedForeignKeys -> Failed
      declarations.isNotEmpty() && !isCollectionSuccessful -> Failed
      deferred.isNotEmpty() -> Deferred(deferred)
      else -> Continue
    }
  }

  private fun reportMisplacedAnnotation(
    annotation: String,
    symbol: KSAnnotated
  ) = environment.logger.error(
    message = "$annotation is only valid on a @Table: " +
        ((symbol as? KSClassDeclaration)?.displayName() ?: symbol.toString()),
    symbol = symbol
  )
}

private fun KSAnnotated.validateTable(annotations: ConsumedAnnotations): Boolean {
  val declaration = this as? KSClassDeclaration ?: return validateConsumedAnnotations()
  if (annotations.hasUnresolvedArguments(declaration)) return false
  val persistAll = annotations.table(declaration)?.persistAll ?: return validateConsumedAnnotations()
  return declaration.validateModelMembers(
    annotations = annotations,
    isRequiredProperty = { it.parentDeclaration == declaration && persistAll }
  )
}
