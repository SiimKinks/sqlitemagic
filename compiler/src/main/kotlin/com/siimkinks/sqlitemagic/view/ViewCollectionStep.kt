package com.siimkinks.sqlitemagic.view

import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.siimkinks.sqlitemagic.AnnotationNames.VIEW_ANNOTATION
import com.siimkinks.sqlitemagic.AnnotationNames.VIEW_QUERY_ANNOTATION
import com.siimkinks.sqlitemagic.Environment
import com.siimkinks.sqlitemagic.SelectQuery
import com.siimkinks.sqlitemagic.annotation.View
import com.siimkinks.sqlitemagic.processing.ProcessingStep
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult.Continue
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult.Deferred
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult.Failed
import com.siimkinks.sqlitemagic.utils.ConsumedAnnotations
import com.siimkinks.sqlitemagic.utils.modelConstructor
import com.siimkinks.sqlitemagic.utils.normalizePropertySymbol
import com.siimkinks.sqlitemagic.utils.validateConsumedAnnotations
import com.siimkinks.sqlitemagic.utils.validateModelMembers

internal class ViewCollectionStep(
  private val environment: Environment
) : ProcessingStep {
  override fun process(resolver: Resolver): ProcessingStepResult {
    val annotations = ConsumedAnnotations()
    val querySymbols = resolver
      .getSymbolsWithAnnotation(VIEW_QUERY_ANNOTATION)
      .map(KSAnnotated::normalizePropertySymbol)
      .distinct()
      .toList()
    val orphanQueries = querySymbols.filterNot { it.isDirectViewQueryOwner(annotations) }
    orphanQueries.forEach { symbol ->
      val name = (symbol as? KSDeclaration)?.simpleName?.asString().orEmpty()
      environment.logger.error(
        message = "@ViewQuery must be declared directly inside a @View: $name",
        symbol = symbol
      )
    }

    val (valid, deferred) = resolver
      .getSymbolsWithAnnotation(VIEW_ANNOTATION)
      .partition { it.validateView(annotations) }
    val declarations = valid.filterIsInstance<KSClassDeclaration>()
    environment.setDeferredViewSourceKeys(
      deferred.filterIsInstance<KSClassDeclaration>()
    )
    val selectQueryType = checkNotNull(
      resolver.getClassDeclarationByName(
        resolver.getKSNameFromString(
          checkNotNull(SelectQuery::class.qualifiedName)
        )
      )
    ) {
      "KSP cannot find com.siimkinks.sqlitemagic:sqlitemagic on the classpath of this module. If the module depends " +
          "on it, KSP lost the classpath because several KSP tasks ran in parallel. Update KSP to 2.3.14 or newer."
    }.asStarProjectedType()
    val isCollectionSuccessful = when {
      orphanQueries.isNotEmpty() -> false
      else -> ViewCollector(
        environment = environment,
        resolver = resolver,
        selectQueryType = selectQueryType,
        annotations = annotations
      ).collect(declarations)
    }
    val distinctDeferred = deferred.distinct()
    return when {
      !isCollectionSuccessful -> Failed
      distinctDeferred.isNotEmpty() -> Deferred(distinctDeferred)
      else -> Continue
    }
  }
}

private fun KSAnnotated.validateView(annotations: ConsumedAnnotations): Boolean {
  val declaration = this as? KSClassDeclaration ?: return validateConsumedAnnotations()
  val constructorPropertyNames = declaration
    .modelConstructor()
    ?.parameters
    .orEmpty()
    .mapNotNullTo(mutableSetOf()) { it.name?.toString() }
  return declaration.validateModelMembers(
    annotations = annotations,
    isRequiredProperty = {
      it.parentDeclaration == declaration && it.simpleName.asString() in constructorPropertyNames
    }
  )
}

private fun KSAnnotated.isDirectViewQueryOwner(annotations: ConsumedAnnotations): Boolean {
  val declaration = this as? KSDeclaration ?: return false
  val owner = declaration.parentDeclaration as? KSClassDeclaration ?: return false
  return when {
    annotations.has<View>(owner) -> true
    !owner.isCompanionObject -> false
    else -> (owner.parentDeclaration as? KSClassDeclaration)
      ?.let { annotations.has<View>(it) } == true
  }
}
