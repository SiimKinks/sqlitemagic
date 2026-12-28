package com.siimkinks.sqlitemagic.model

import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.siimkinks.sqlitemagic.annotation.Column
import com.siimkinks.sqlitemagic.annotation.Embedded
import com.siimkinks.sqlitemagic.annotation.FullText
import com.siimkinks.sqlitemagic.annotation.Id
import com.siimkinks.sqlitemagic.annotation.IgnoreColumn
import com.siimkinks.sqlitemagic.annotation.Index
import com.siimkinks.sqlitemagic.annotation.RowId
import com.siimkinks.sqlitemagic.annotation.Unique
import com.siimkinks.sqlitemagic.element.RoundTypeElement
import com.siimkinks.sqlitemagic.foreignkey.ForeignKeySeed
import com.siimkinks.sqlitemagic.utils.ConsumedAnnotations
import com.siimkinks.sqlitemagic.utils.qualifiedNameOrSimpleName
import com.siimkinks.sqlitemagic.writer.OriginatingFiles

internal data class PropertySourceKey(
  val parentName: String,
  val propertyName: String
)

internal interface RoundPropertyShape {
  val sourceDeclaration: KSDeclaration
  val isConstructorProperty: Boolean
  val isInherited: Boolean
  val isMutable: Boolean
  val isReadable: Boolean
  val isWritable: Boolean
  val name: String
}

internal data class RoundPropertyMetadata(
  val roundTypeElement: RoundTypeElement,
  override val sourceDeclaration: KSDeclaration,
  override val isConstructorProperty: Boolean,
  override val isInherited: Boolean,
  override val isMutable: Boolean,
  override val isReadable: Boolean,
  override val isWritable: Boolean
) : RoundTypeElement by roundTypeElement, RoundPropertyShape {
  override val name get() = sourceDeclaration.simpleName.asString()
}

internal data class PropertyRoundAnnotations(
  val column: Column?,
  val embedded: Embedded?,
  val id: KSAnnotation?,
  val ignoreColumn: IgnoreColumn?,
  val index: Index?,
  val unique: Unique?,
  val rowId: RowId?,
  val fullText: List<FullText>,
  val foreignKeys: List<ForeignKeySeed>
) {
  companion object {
    internal fun from(
      symbol: KSAnnotated,
      annotations: ConsumedAnnotations
    ) = with(annotations) {
      PropertyRoundAnnotations(
        column = column(symbol),
        embedded = embedded(symbol),
        id = raw(
          symbol = symbol,
          annotationClass = Id::class
        ),
        ignoreColumn = ignoreColumn(symbol),
        index = index(symbol),
        unique = unique(symbol),
        rowId = rowId(symbol),
        fullText = fullTexts(symbol),
        foreignKeys = foreignKeys(symbol)
      )
    }
  }
}

internal data class PropertyRoundElement(
  val metadata: RoundPropertyMetadata,
  val annotations: PropertyRoundAnnotations,
) : RoundTypeElement by metadata, RoundPropertyShape by metadata

internal data class TableRoundElement(
  val table: TableElement,
  val originatingFiles: OriginatingFiles,
  val sourceDeclaration: KSClassDeclaration,
  val sourceProperties: Map<PropertyPath, KSPropertyDeclaration>
)

internal fun KSPropertyDeclaration.toPropertySourceKey() = PropertySourceKey(
  parentName = parentDeclaration?.qualifiedNameOrSimpleName().orEmpty(),
  propertyName = simpleName.asString()
)
