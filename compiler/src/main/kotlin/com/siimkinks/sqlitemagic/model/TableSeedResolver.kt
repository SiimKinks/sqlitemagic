package com.siimkinks.sqlitemagic.model

import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.Origin.SYNTHETIC
import com.siimkinks.sqlitemagic.Environment
import com.siimkinks.sqlitemagic.GenerationNames
import com.siimkinks.sqlitemagic.SqlAffinity.BLOB
import com.siimkinks.sqlitemagic.SqlAffinity.INTEGER
import com.siimkinks.sqlitemagic.SqlStorageType.INT
import com.siimkinks.sqlitemagic.SqlStorageType.LONG
import com.siimkinks.sqlitemagic.SqlStorageType.SHORT
import com.siimkinks.sqlitemagic.annotation.Id
import com.siimkinks.sqlitemagic.annotation.TableOption
import com.siimkinks.sqlitemagic.annotation.TableOption.TEMPORARY
import com.siimkinks.sqlitemagic.annotation.TableOption.WITHOUT_ROWID
import com.siimkinks.sqlitemagic.element.ParsedType
import com.siimkinks.sqlitemagic.element.TypeKey
import com.siimkinks.sqlitemagic.fulltext.FullTextIndexResolver
import com.siimkinks.sqlitemagic.model.AutoIncrementMode.AUTOMATIC
import com.siimkinks.sqlitemagic.model.AutoIncrementMode.DISABLED
import com.siimkinks.sqlitemagic.model.AutoIncrementMode.ENABLED
import com.siimkinks.sqlitemagic.utils.displayName
import com.siimkinks.sqlitemagic.utils.getArgument

internal class TableSeedResolver(
  private val environment: Environment,
  private val tableSeeds: Map<TypeKey, TableSeed>,
  private val reporter: ModelCollectionReporter,
  private val fullTextIndexResolver: FullTextIndexResolver
) {
  private val resolvedIdColumns = mutableMapOf<TypeKey, ColumnElement?>()

  fun resolve() = tableSeeds
    .values
    .mapNotNull(::materializeTableElement)

  private fun materializeTableElement(seed: TableSeed) = reporter
    .takeIfNoNewErrors {
      val properties = seed.propertySeeds.mapNotNull {
        materializePropertyElement(
          tableSeed = seed,
          property = it,
          resolvingIds = emptySet()
        )
      }
      TableElement(
        parsedType = seed.parsedType,
        identity = seed.identity,
        artifactStem = seed.artifactStem,
        declarationOrder = seed.declarationOrder,
        options = seed.options,
        construction = seed.construction,
        properties = properties,
        isPublic = seed.isPublic,
        fullTextIndexes = fullTextIndexResolver.resolve(
          seed = seed,
          columns = properties.flatMap(PropertyElement::flattenedColumns)
        )
      ).also { table ->
        validateTableColumns(
          table = table,
          seed = seed
        )
      }
    }

  private fun materializePropertyElement(
    tableSeed: TableSeed,
    property: PropertySeed,
    resolvingIds: Set<TypeKey>
  ): PropertyElement? = when (property) {
    is ColumnSeed -> resolveColumnElement(
      tableSeed = tableSeed,
      seed = property,
      resolvingIds = resolvingIds
    )?.let(::ColumnPropertyElement)
    is EmbeddedSeed -> EmbeddedPropertyElement(
      access = property.access,
      deserializedType = property.roundElement.parsedType,
      isNullable = property.roundElement.canBeNull,
      construction = property.construction,
      properties = property.properties.mapNotNull {
        materializePropertyElement(
          tableSeed = tableSeed,
          property = it,
          resolvingIds = resolvingIds
        )
      }
    )
  }

  private fun resolveColumnElement(
    tableSeed: TableSeed,
    seed: ColumnSeed,
    resolvingIds: Set<TypeKey>
  ): ColumnElement? = when {
    seed === tableSeed.idSeed -> resolveIdColumn(
      tableSeed = tableSeed,
      resolvingIds = resolvingIds + tableSeed.typeKey
    )
    else -> materializeColumnElement(
      tableSeed = tableSeed,
      seed = seed,
      resolvingIds = resolvingIds
    )
  }

  private fun resolveIdColumn(
    tableSeed: TableSeed,
    resolvingIds: Set<TypeKey>
  ): ColumnElement? {
    if (tableSeed.typeKey in resolvedIdColumns) {
      return resolvedIdColumns[tableSeed.typeKey]
    }
    val idSeed = tableSeed.idSeed ?: return null
    val idColumn = materializeColumnElement(
      tableSeed = tableSeed,
      seed = idSeed,
      resolvingIds = resolvingIds
    )
    resolvedIdColumns[tableSeed.typeKey] = idColumn
    return idColumn
  }

  private fun materializeColumnElement(
    tableSeed: TableSeed,
    seed: ColumnSeed,
    resolvingIds: Set<TypeKey>
  ): ColumnElement? {
    val relationship = seed.relationshipTypeKey?.let {
      resolveRelationshipElement(
        source = seed,
        targetTypeKey = it,
        sourceTableOptions = tableSeed.options,
        resolvingIds = resolvingIds
      )
    }
    if (seed.relationshipTypeKey != null && relationship == null) return null
    val serializedType = relationship?.referencedIdSerializedType
      ?: seed.transformer?.serializedType
      ?: seed.roundElement.parsedType
    val storageType = serializedType.sqlStorageType
    if (storageType == null) {
      reporter.error(
        message = "Persisted property type must be a supported SQLite type, transformed type, " +
            "or @Table relationship: ${seed.diagnosticPath}; ${seed.roundElement.qualifiedName}",
        symbol = seed.roundElement.sourceDeclaration
      )
      return null
    }
    if (seed.idAnnotation != null && storageType.affinity == BLOB) {
      reporter.error(
        message = "BLOB storage types cannot be used as explicit @Id columns: ${seed.diagnosticPath}",
        symbol = seed.roundElement.sourceDeclaration
      )
      return null
    }
    val autoIncrementMode = seed.idAnnotation?.autoIncrementMode()
    val id = autoIncrementMode?.let { mode ->
      val withoutRowId = WITHOUT_ROWID in tableSeed.options
      val compatible = storageType in ROW_ID_STORAGE_TYPES && relationship == null
      when {
        withoutRowId && mode == ENABLED -> reporter.error(
          message = "WITHOUT_ROWID does not support explicit auto-increment: ${seed.diagnosticPath}",
          symbol = seed.roundElement.sourceDeclaration
        )
        mode == ENABLED && !compatible -> reporter.error(
          message = "Explicit auto-increment requires an INTEGER-compatible ID: ${seed.diagnosticPath}",
          symbol = seed.roundElement.sourceDeclaration
        )
      }
      IdElement(
        isAutoIncrement = !withoutRowId && compatible && mode != DISABLED,
        canAssignGeneratedId = seed.access.isMutable,
        isNotNullKey = withoutRowId || storageType.affinity == INTEGER,
        isPrimaryKey = !tableSeed.hasRowId
      )
    }
    return ColumnElement(
      access = seed.access,
      deserializedType = seed.roundElement.parsedType,
      isNullable = seed.roundElement.canBeNull,
      columnName = seed.columnName,
      isValueNullable = seed.isModelPathNullable || relationship?.referencedIdIsNullable == true,
      isModelPathNullable = seed.isModelPathNullable,
      defaultValue = seed.explicitDefaultValue ?: when {
        seed.isModelPathNullable -> "NULL"
        relationship != null || tableSeed.isInUniqueIndex(seed) -> null
        else -> storageType.defaultValue
      },
      hasExplicitDefault = seed.explicitDefaultValue != null,
      transformer = seed.transformer,
      relationship = relationship,
      id = id,
      isUnique = seed.isUnique,
      index = seed.index,
      belongsToIndex = seed.belongsToIndex,
      isRowId = seed.isRowId,
      fullTextMemberships = seed.fullText.map { fullText ->
        FullTextMembership(
          index = fullText.index,
          role = fullText.role
        )
      }
    )
  }

  private fun resolveRelationshipElement(
    source: ColumnSeed,
    targetTypeKey: TypeKey,
    sourceTableOptions: Set<TableOption>,
    resolvingIds: Set<TypeKey>
  ): RelationshipElement? {
    val durableTarget = environment.tableElements[targetTypeKey]
    if (durableTarget != null) {
      val targetId = durableTarget.idColumn
      if (targetId == null) {
        reporter.error(
          message = "Relationship target must declare an explicit @Id: " +
              "${source.diagnosticPath}; ${durableTarget.modelName}",
          symbol = source.roundElement.sourceDeclaration
        )
        return null
      }
      return createRelationshipElement(
        source = source,
        sourceTableOptions = sourceTableOptions,
        targetType = durableTarget.parsedType,
        targetTableName = durableTarget.tableName,
        targetArtifactStem = durableTarget.artifactStem,
        targetTableOptions = durableTarget.options,
        targetConstruction = durableTarget.construction,
        targetId = targetId
      )
    }
    val targetSeed = tableSeeds[targetTypeKey]
    if (targetSeed == null) {
      reporter.error(
        message = "Persisted property type must be a supported SQLite type, transformed type, " +
            "or @Table relationship: ${source.diagnosticPath}; ${source.roundElement.qualifiedName}",
        symbol = source.roundElement.sourceDeclaration
      )
      return null
    }
    if (targetTypeKey in resolvingIds) {
      reporter.error(
        message = "Recursive relationship cycle: ${source.diagnosticPath}",
        symbol = source.roundElement.sourceDeclaration
      )
      return null
    }
    if (targetSeed.idSeed == null) {
      reporter.error(
        message = "Relationship target must declare an explicit @Id: " +
            "${source.diagnosticPath}; ${targetSeed.classDeclaration.displayName()}",
        symbol = source.roundElement.sourceDeclaration
      )
      return null
    }
    val targetId = resolveIdColumn(
      tableSeed = targetSeed,
      resolvingIds = resolvingIds + targetTypeKey
    ) ?: return null
    return createRelationshipElement(
      source = source,
      sourceTableOptions = sourceTableOptions,
      targetType = targetSeed.parsedType,
      targetTableName = targetSeed.tableName,
      targetArtifactStem = targetSeed.artifactStem,
      targetTableOptions = targetSeed.options,
      targetConstruction = targetSeed.construction,
      targetId = targetId
    )
  }

  private fun createRelationshipElement(
    source: ColumnSeed,
    sourceTableOptions: Set<TableOption>,
    targetType: ParsedType,
    targetTableName: String,
    targetArtifactStem: String,
    targetTableOptions: Set<TableOption>,
    targetConstruction: ModelConstruction,
    targetId: ColumnElement
  ): RelationshipElement? {
    val targetTypeName = targetType.qualifiedName.substringAfterLast('.')
    if (!isValidRelationshipSchema(
        source = source,
        sourceTableOptions = sourceTableOptions,
        targetTableOptions = targetTableOptions,
        targetName = targetTypeName
      )
    ) return null

    val canConstructWithOnlyId = targetConstruction.canConstructWithOnly(targetId.access.path)
    if (targetId.relationship?.canConstructWithOnlyId == false) {
      reporter.error(
        message = "A relationship-backed @Id target must be constructible from only its own @Id: " +
            source.diagnosticPath,
        symbol = source.roundElement.sourceDeclaration
      )
      return null
    }
    if (!source.isHandledRecursively && !canConstructWithOnlyId) {
      reporter.error(
        message = "A non-recursive relationship target must be constructible from only its @Id: " +
            "${source.diagnosticPath}; $targetTypeName",
        symbol = source.roundElement.sourceDeclaration
      )
      return null
    }
    return RelationshipElement(
      referencedTableType = targetType,
      referencedTableName = targetTableName,
      referencedIdProperty = targetId.access.path,
      referencedIdColumnName = targetId.columnName,
      referencedIdType = targetId.deserializedType,
      referencedIdSerializedType = targetId.serializedType,
      referencedIdTransformer = targetId.transformer,
      referencedIdIsNullable = targetId.isValueNullable || targetId.serializedValueCanBeNull,
      isHandledRecursively = source.isHandledRecursively,
      onDeleteCascade = source.onDeleteCascade,
      canConstructWithOnlyId = canConstructWithOnlyId,
      needsGeneratedId = targetId.id?.run { isAutoIncrement && !canAssignGeneratedId } == true ||
          targetId.needsGeneratedRelationshipId,
      referencedTableNames = GenerationNames(targetArtifactStem),
      referencedIdRelationship = targetId.relationship
    )
  }

  private fun isValidRelationshipSchema(
    source: ColumnSeed,
    sourceTableOptions: Set<TableOption>,
    targetTableOptions: Set<TableOption>,
    targetName: String
  ): Boolean {
    val sourceIsTemporary = TEMPORARY in sourceTableOptions
    val targetIsTemporary = TEMPORARY in targetTableOptions
    return when {
      !sourceIsTemporary && targetIsTemporary -> reporter.error(
        message = "Persistent table relationships cannot target temporary tables: " +
            "${source.diagnosticPath}; $targetName",
        symbol = source.roundElement.sourceDeclaration
      )
      sourceIsTemporary && !targetIsTemporary && source.onDeleteCascade -> reporter.error(
        message = "Cross-schema relationships cannot use onDeleteCascade: ${source.diagnosticPath}; $targetName",
        symbol = source.roundElement.sourceDeclaration
      )
      else -> true
    }
  }

  private fun validateTableColumns(
    table: TableElement,
    seed: TableSeed
  ) {
    val modelName = seed.classDeclaration.displayName()
    if (table.allColumns.isEmpty()) {
      reporter.error(
        message = "Table must define at least one persisted column: $modelName",
        symbol = seed.classDeclaration
      )
      return
    }
    fun describe(column: ColumnElement) = "$modelName.${column.access.path.displayName}"
    val duplicateColumn = table.allColumns
      .groupBy(ColumnElement::columnName)
      .values
      .firstOrNull { it.size > 1 }
    if (duplicateColumn != null) {
      val duplicateColumnsDescription = duplicateColumn.joinToString(transform = ::describe)
      reporter.error(
        message = "Duplicate column name '${duplicateColumn.first().columnName}': $duplicateColumnsDescription",
        symbol = seed.classDeclaration
      )
    }
    table.allColumns
      .groupBy(ColumnElement::fieldName)
      .values
      .firstOrNull { it.distinctBy(ColumnElement::columnName).size > 1 }
      ?.let { columns ->
        val columnsDescription = columns.joinToString(transform = ::describe)
        reporter.error(
          message = "Duplicate generated column name '${columns.first().fieldName}': $columnsDescription",
          symbol = seed.classDeclaration
        )
      }
    val idColumn = table.idColumn
    if (table.rowIdColumn != null && idColumn?.sqlStorageType?.affinity == INTEGER) {
      reporter.error(
        message = "@RowId requires an @Id that is not stored as INTEGER; ${describe(idColumn)} already is the row " +
            "ID: ${describe(table.rowIdColumn)}",
        symbol = seed.classDeclaration
      )
    }
    if (WITHOUT_ROWID in table.options && (idColumn == null || idColumn.isValueNullable)) {
      val idDescription = idColumn?.let(::describe) ?: modelName
      reporter.error(
        message = "WITHOUT_ROWID requires an explicit non-null @Id: $idDescription",
        symbol = seed.classDeclaration
      )
    }
  }
}

private val ROW_ID_STORAGE_TYPES = setOf(INT, SHORT, LONG)

private fun KSAnnotation.autoIncrementMode(): AutoIncrementMode {
  val autoIncrementArgument = getArgument(Id::autoIncrement)
  return when {
    autoIncrementArgument.origin == SYNTHETIC -> AUTOMATIC
    autoIncrementArgument.value == true -> ENABLED
    else -> DISABLED
  }
}
