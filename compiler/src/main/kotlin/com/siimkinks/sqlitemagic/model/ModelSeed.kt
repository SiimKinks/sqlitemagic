package com.siimkinks.sqlitemagic.model

import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.siimkinks.sqlitemagic.annotation.FullText
import com.siimkinks.sqlitemagic.annotation.FullTextIndex
import com.siimkinks.sqlitemagic.annotation.TableOption
import com.siimkinks.sqlitemagic.element.ParsedType
import com.siimkinks.sqlitemagic.element.TypeKey
import com.siimkinks.sqlitemagic.foreignkey.ForeignKeySeed
import com.siimkinks.sqlitemagic.index.compositeIndexIncludes
import com.siimkinks.sqlitemagic.internal.SqliteSchemaIdentity
import com.siimkinks.sqlitemagic.internal.SqliteSchemaProvider
import com.siimkinks.sqlitemagic.transformer.TransformerElement

internal sealed interface PropertySeed {
  val roundElement: PropertyRoundElement
}

internal data class ColumnSeed(
  override val roundElement: PropertyRoundElement,
  val diagnosticPath: String,
  val access: PropertyAccess,
  val columnName: String,
  val isModelPathNullable: Boolean,
  val explicitDefaultValue: String?,
  val transformer: TransformerElement?,
  val relationshipTypeKey: TypeKey?,
  val isHandledRecursively: Boolean,
  val idAnnotation: KSAnnotation?,
  val isUnique: Boolean,
  val index: FieldIndexElement?,
  val belongsToIndex: String?,
  val isRowId: Boolean,
  val fullText: List<FullText>,
  val foreignKeys: List<ForeignKeySeed>
) : PropertySeed

internal data class EmbeddedSeed(
  override val roundElement: PropertyRoundElement,
  val access: PropertyAccess,
  val construction: ModelConstruction,
  val properties: List<PropertySeed>
) : PropertySeed

internal data class TableSeed(
  val classDeclaration: KSClassDeclaration,
  val parsedType: ParsedType,
  val identity: SqliteSchemaIdentity,
  val artifactStem: String,
  val declarationOrder: Int,
  val options: Set<TableOption>,
  val uniqueCompositeIndexName: String?,
  val fullTextIndexes: List<FullTextIndex>,
  val foreignKeys: List<ForeignKeySeed>,
  val construction: ModelConstruction,
  val propertySeeds: List<PropertySeed>,
  val isPublic: Boolean
) : ParsedType by parsedType, SqliteSchemaProvider by identity {
  val tableName get() = rawName
  val idSeed = propertySeeds
    .filterIsInstance<ColumnSeed>()
    .singleOrNull { it.idAnnotation != null }
  val hasRowId = propertySeeds
    .filterIsInstance<ColumnSeed>()
    .any(ColumnSeed::isRowId)
  val columnSeeds get() = propertySeeds.flatMap(PropertySeed::columnSeeds)

  fun isInUniqueIndex(column: ColumnSeed) = column.index?.isUnique == true ||
      uniqueCompositeIndexName?.compositeIndexIncludes(column.belongsToIndex) == true

  fun isInForeignKey(column: ColumnSeed) = column.foreignKeys.isNotEmpty() || foreignKeys.any { foreignKey ->
    foreignKey.columns.any { it.equals(other = column.columnName, ignoreCase = true) }
  }
}

private fun PropertySeed.columnSeeds(): List<ColumnSeed> = when (this) {
  is ColumnSeed -> listOf(this)
  is EmbeddedSeed -> properties.flatMap(PropertySeed::columnSeeds)
}
