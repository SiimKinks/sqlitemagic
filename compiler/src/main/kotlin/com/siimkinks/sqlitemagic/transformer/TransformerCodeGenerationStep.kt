package com.siimkinks.sqlitemagic.transformer

import com.google.devtools.ksp.processing.Resolver
import com.siimkinks.sqlitemagic.Environment
import com.siimkinks.sqlitemagic.processing.ProcessingStep
import com.siimkinks.sqlitemagic.processing.writeEach

internal class TransformerCodeGenerationStep(
  private val environment: Environment
) : ProcessingStep {
  private val generatedDescriptors = mutableSetOf<String>()

  override fun process(resolver: Resolver) = environment.writeEach(
    elements = environment.transformerElementsForCurrentRound.values
  ) { roundTransformer ->
    val transformer = roundTransformer.toTransformerElement()
    when {
      transformer.isDefaultTransformer -> Unit
      environment.incrementalProcessing.hasGeneratedDescriptor(
        resolver = resolver,
        selectorName = transformer.sqlTypeSelectorName
      ) -> Unit
      !generatedDescriptors.add(transformer.typeKey) -> Unit
      else -> environment.incrementalProcessing.writeUnit(
        key = "transformer ${transformer.typeKey}",
        sources = roundTransformer.originatingFiles,
        originatingFiles = roundTransformer.originatingFiles,
        content = { listOf(transformer.toString()) },
        generate = {
          TransformerSqlTypeWriter(
            transformer = transformer,
            codeGenerator = environment.codeGenerator
          ).write(roundTransformer.originatingFiles)
        }
      )
    }
  }
}
