package com.siimkinks.sqlitemagic.incremental

import com.google.devtools.ksp.containingFile
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.siimkinks.sqlitemagic.utils.resolveClassDeclaration

internal class SourceOrderedResolver(
  private val delegate: Resolver,
  cleanFiles: Collection<KSFile>,
  private val generatedSources: Set<String>
) : Resolver by delegate {
  private val cleanSymbols by lazy {
    cleanFiles
      .asSequence()
      .flatMap(KSFile::declarations)
      .flatMap(KSDeclaration::annotatedNodes)
      .flatMap { symbol -> symbol.annotationNames().map { it to symbol } }
      .groupBy(
        keySelector = { (annotationName, _) -> annotationName },
        valueTransform = { (_, symbol) -> symbol }
      )
  }

  override fun getSymbolsWithAnnotation(
    annotationName: String,
    inDepth: Boolean
  ): Sequence<KSAnnotated> = delegate
    .getSymbolsWithAnnotation(
      annotationName = annotationName,
      inDepth = inDepth
    )
    .plus(cleanSymbols[annotationName].orEmpty())
    .sortedWith(
      compareBy(
        { it.containingFile?.filePath in generatedSources },
        { it.containingFile?.filePath }
      )
    )
}

private fun KSAnnotated.annotationNames() = annotations
  .mapNotNull {
    it.annotationType
      .resolve()
      .declaration
      .resolveClassDeclaration()
      ?.qualifiedName
      ?.asString()
  }
  .distinct()

private fun KSDeclaration.annotatedNodes(): Sequence<KSAnnotated> = sequence {
  yield(this@annotatedNodes)
  when (val declaration = this@annotatedNodes) {
    is KSClassDeclaration -> yieldAll(declaration.declarations.flatMap(KSDeclaration::annotatedNodes))
    is KSFunctionDeclaration -> yieldAll(declaration.parameters)
    is KSPropertyDeclaration -> yieldAll(
      listOfNotNull(
        declaration.getter,
        declaration.setter?.parameter,
        declaration.setter,
        declaration.backingField
      )
    )
  }
}
