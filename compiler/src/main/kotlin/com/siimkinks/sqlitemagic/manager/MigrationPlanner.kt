package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.SqlAffinity.INTEGER
import com.siimkinks.sqlitemagic.utils.quoteSqlIdentifier

internal enum class TableMigrationOperation {
  APPEND_COLUMNS,
  REBUILD
}

internal object MigrationPlanner {
  fun plan(diff: SchemaDiff): TableMigrationPlan {
    val currentReferencesByTableName = linkedMapOf<String, Set<String>>()
    val migrationReferencesByTableName = linkedMapOf<String, Set<String>>()
    diff.currentTables.forEach { table ->
      val currentReferences = table.structure.normalizedReferencedTableNames()
      currentReferencesByTableName[table.name] = currentReferences
      val previousReferences = diff.transitionByCurrentName[table.name]
        ?.takeIf { it.changed || it.renamed }
        ?.previous
        ?.structure
        ?.normalizedReferencedTableNames()
        .orEmpty()
      migrationReferencesByTableName[table.name] = currentReferences + previousReferences
    }
    diff.removedTables.associateTo(destination = migrationReferencesByTableName) { table ->
      table.name to table.structure.normalizedReferencedTableNames()
    }
    val dependencyGraph = ForeignKeyGraph(
      tableNames = migrationReferencesByTableName.keys,
      referencesByTableName = migrationReferencesByTableName
    )
    val operationsByTableName = diff.changedTransitions.associate { transition ->
      transition.current.name to tableMigrationOperation(
        from = transition.previous.structure,
        to = transition.current.structure,
        renamed = transition.renamed
      )
    }
    val changedTableNames = operationsByTableName.keys
    val dependentRebuildTables = dependencyGraph.dependentRebuildClosure(
      previousNamesByCurrentName = diff.renamedTables,
      changedTables = operationsByTableName
        .filterValues(TableMigrationOperation.REBUILD::equals)
        .keys,
      newTables = diff.newTableNames,
      removedTables = diff.removedTableNames
    )
    val rebuildTables = dependentRebuildTables.ifEmpty { changedTableNames }
    val newTablesByName = diff.newTables.associateBy { it.name.normalizedSqlIdentifier() }
    val rebuildReferencedTableNames = rebuildTables.flatMapTo(
      destination = linkedSetOf(),
      transform = currentReferencesByTableName::getValue
    )
    val pendingReferences = ArrayDeque(rebuildReferencedTableNames)
    while (pendingReferences.isNotEmpty()) {
      newTablesByName[pendingReferences.removeFirst()]
        ?.structure
        ?.normalizedReferencedTableNames()
        ?.filterTo(
          destination = pendingReferences,
          predicate = rebuildReferencedTableNames::add
        )
    }
    val prerequisiteNewTables = diff.currentTables.filter { table ->
      table.name in diff.newTableNames &&
          table.name.normalizedSqlIdentifier() in rebuildReferencedTableNames
    }
    val prerequisiteNewTableNames = prerequisiteNewTables.mapTo(
      destination = linkedSetOf(),
      transform = TableSnapshot::name
    )
    val directRebuilds = diff.transitions
      .asSequence()
      .filter { transition ->
        transition.changed && transition.current.name !in dependentRebuildTables
      }
      .map { transition ->
        TableChange(
          from = transition.previous,
          to = transition.current,
          operation = operationsByTableName.getValue(transition.current.name)
        )
      }
      .toList()
    val batchedChangesByCurrentName = diff.currentTables
      .filter { it.name in dependentRebuildTables }
      .associate { table ->
        table.name to TableChange(
          from = diff.transitionByCurrentName.getValue(table.name).previous,
          to = table,
          operation = TableMigrationOperation.REBUILD
        )
      }
    val batchedCopyGroups = ForeignKeyGraph(
      tableNames = batchedChangesByCurrentName.keys,
      referencesByTableName = currentReferencesByTableName
    )
      .groupReferencesFirst()
      .map { group -> group.map(batchedChangesByCurrentName::getValue) }
    val batchedRebuilds = batchedCopyGroups.flatten()
    val droppedTablesByName = (batchedRebuilds.map(TableChange::from) + diff.removedTables)
      .associateBy(TableSnapshot::name)
    val dropGroups = ForeignKeyGraph(
      tableNames = droppedTablesByName.keys,
      referencesByTableName = droppedTablesByName.mapValues { (_, table) ->
        table.structure.normalizedReferencedTableNames()
      }
    )
      .groupReferencesFirst()
      .asReversed()
      .map { group -> group.map(droppedTablesByName::getValue) }
    val batchedTableNames = batchedRebuilds
      .asSequence()
      .flatMap { sequenceOf(it.from.name, it.to.name) }
      .mapTo(
        destination = hashSetOf(),
        transform = String::normalizedSqlIdentifier
      )
    val (batchedPrerequisiteNewTables, earlyPrerequisiteNewTables) = prerequisiteNewTables.partition { table ->
      currentReferencesByTableName
        .getValue(table.name)
        .any(batchedTableNames::contains)
    }
    val remainingNewTables = diff.currentTables.filter { table ->
      table.name in diff.newTableNames && table.name !in prerequisiteNewTableNames
    }
    val simpleRenames = diff.transitions
      .asSequence()
      .filter { transition ->
        transition.renamed &&
            !transition.changed &&
            transition.current.name !in dependentRebuildTables
      }
      .map { transition ->
        TableRename(
          previousName = transition.previous.name,
          currentName = transition.current.name
        )
      }
      .toList()
    val rebuiltPreviousTableNames = (directRebuilds + batchedRebuilds)
      .asSequence()
      .filter { it.operation == TableMigrationOperation.REBUILD }
      .mapTo(destination = linkedSetOf()) { it.from.name }
    val rebuiltCurrentTableNames = (directRebuilds + batchedRebuilds)
      .asSequence()
      .filter { it.operation == TableMigrationOperation.REBUILD }
      .mapTo(destination = linkedSetOf()) { it.to.name }
    val indexTransitionsByName = diff.indexTransitions.associateBy { it.previous.name }
    val indexTransitionsByCurrentName = diff.indexTransitions.associateBy { it.current.name }
    val indexDrops = diff.previousIndices.filterTo(arrayListOf()) { index ->
      val transition = indexTransitionsByName[index.name]
      index.structure.forTable !in rebuiltPreviousTableNames && (transition == null || transition.changed)
    }
    val indexCreates = diff.currentIndices.filterTo(arrayListOf()) { index ->
      val transition = indexTransitionsByCurrentName[index.name]
      transition == null ||
          transition.changed ||
          index.structure.forTable in rebuiltCurrentTableNames ||
          index.structure.forTable in diff.newTableNames
    }
    val unchangedFullTextIndexNames = diff.fullTextIndexTransitions
      .filterNot(FullTextIndexTransition::changed)
      .mapTo(destination = hashSetOf()) { it.current.name }
    val replacedPreviousTableNames = rebuiltPreviousTableNames + simpleRenames.map(TableRename::previousName)
    val replacedCurrentTableNames = rebuiltCurrentTableNames + simpleRenames.map(TableRename::currentName)
    val fullTextDrops = diff.previousFullTextIndices.filter { index ->
      index.name !in unchangedFullTextIndexNames || index.forTable in replacedPreviousTableNames
    }
    val fullTextCreates = diff.currentFullTextIndices.filter { index ->
      index.name !in unchangedFullTextIndexNames || index.forTable in replacedCurrentTableNames
    }
    return TableMigrationPlan(
      prerequisiteNewTables = earlyPrerequisiteNewTables,
      batchedPrerequisiteNewTables = batchedPrerequisiteNewTables,
      simpleRenames = simpleRenames,
      directRebuilds = directRebuilds,
      batchedCopyGroups = batchedCopyGroups,
      dropGroups = dropGroups,
      removedTables = dropGroups
        .flatten()
        .filter { it.name in diff.removedTableNames },
      remainingNewTables = remainingNewTables,
      indexDrops = indexDrops,
      indexCreates = indexCreates,
      fullTextDrops = fullTextDrops,
      fullTextCreates = fullTextCreates
    )
  }
}

private fun tableMigrationOperation(
  from: TableStructure,
  to: TableStructure,
  renamed: Boolean
) = when {
  renamed || from.name != to.name -> TableMigrationOperation.REBUILD
  from.columns.size >= to.columns.size -> TableMigrationOperation.REBUILD
  !(from.columns zip to.columns)
    .all { (fromColumn, toColumn) -> fromColumn.sameSchemaAs(toColumn) } -> TableMigrationOperation.REBUILD
  !equivalentTableOptionsForMigration(from = from, to = to) -> TableMigrationOperation.REBUILD
  !to.columns
    .asSequence()
    .drop(from.columns.size)
    .all(ColumnStructure::canBeAddedWithAlterTable) -> TableMigrationOperation.REBUILD
  else -> TableMigrationOperation.APPEND_COLUMNS
}

private fun equivalentTableOptionsForMigration(
  from: TableStructure,
  to: TableStructure
) = normalizeSql(
  schema = from.schema.withoutTableColumns(),
  ownTableName = from.name,
  renames = emptyMap()
) == normalizeSql(
  schema = to.schema.withoutTableColumns(),
  ownTableName = to.name,
  renames = emptyMap()
)

internal data class TableRename(
  val previousName: String,
  val currentName: String
)

internal data class TableChange(
  val from: TableSnapshot,
  val to: TableSnapshot,
  val operation: TableMigrationOperation
) {
  private val currentColumnsByName = to.structure.columns.associateBy(ColumnStructure::lookupName)
  private val previousColumnNames = from.structure.columns.mapTo(
    destination = hashSetOf(),
    transform = ColumnStructure::lookupName
  )
  val copiedColumns = from.structure.columns.mapNotNull { previous ->
    currentColumnsByName[previous.lookupName]?.let { current ->
      ColumnCopy(
        previous = previous,
        current = current,
        gainsNotNull = current.isNotNullIn(to.structure) && !previous.isNotNullIn(from.structure)
      )
    }
  }
  val droppedColumns = from.structure.columns.filterNot { it.lookupName in currentColumnsByName }
  val addedColumns = to.structure.columns.filterNot { it.lookupName in previousColumnNames }
  val columnsWithoutValue = addedColumns.filter { it.requiresValueDuringRebuild(table = to.structure) }
  val replacedId = from.structure.columns
    .firstOrNull(ColumnStructure::isRowIdAlias)
    ?.let { previous ->
      addedColumns
        .firstOrNull(ColumnStructure::isRowIdAlias)
        ?.let { current ->
          ColumnCopy(
            previous = previous,
            current = current,
            gainsNotNull = false
          )
        }
    }
  val valueCopies = listOfNotNull(replacedId) + copiedColumns
  val rowIdCopy = rowIdCopy(
    from = from.structure,
    to = to.structure,
    addedColumns = addedColumns
  )
  val discardedColumns = droppedColumns.filterNot { it == rowIdCopy?.sourceColumn || it == replacedId?.previous }
  val copiesRows get() = valueCopies.isNotEmpty() && columnsWithoutValue.isEmpty()
  val filledReferences = addedColumns.filter { column ->
    column.cascadeReference() != null &&
        column != replacedId?.current &&
        (column.hasDefault || column.isRowIdAlias)
  }
  val missingReferenceConditions = valueCopies
    .map(ColumnCopy::current)
    .plus(filledReferences)
    .mapNotNull(ColumnStructure::missingReferenceCondition)
  val nullRowColumns = copiedColumns
    .filter(ColumnCopy::deletesNullRows)
    .map(ColumnCopy::previous)
  val transformedImplicitDefaultColumns = addedColumns.filter(ColumnStructure::transformedImplicitDefault) +
      copiedColumns
        .filter(ColumnCopy::defaultsNullWithTransformedImplicitDefault)
        .map(ColumnCopy::current)
}

internal data class ColumnCopy(
  val previous: ColumnStructure,
  val current: ColumnStructure,
  private val gainsNotNull: Boolean
) {
  private val defaultsNull get() = gainsNotNull && current.notNullDefault != null
  val deletesNullRows get() = gainsNotNull && current.notNullDefault == null
  val defaultsNullWithTransformedImplicitDefault get() = defaultsNull && current.transformedImplicitDefault
  val defaultsNullReference get() = defaultsNull && current.cascadeReference() != null
  val sourceValue
    get() = when {
      defaultsNull -> "IFNULL(${quoteSqlIdentifier(previous.name)}, ${current.notNullDefault})"
      else -> quoteSqlIdentifier(previous.name)
    }
}

internal data class RowIdCopy(
  val destination: String,
  val source: String,
  val sourceColumn: ColumnStructure?
)

private fun rowIdCopy(
  from: TableStructure,
  to: TableStructure,
  addedColumns: List<ColumnStructure>
): RowIdCopy? {
  val previousRowId = from.columns.firstOrNull(ColumnStructure::rowId)
  val currentRowId = to.columns.firstOrNull(ColumnStructure::rowId)
  return when {
    currentRowId != null && currentRowId in addedColumns -> from
      .rowIdSource(previousRowId)
      ?.let { source ->
        RowIdCopy(
          destination = quoteSqlIdentifier(currentRowId.name),
          source = source,
          sourceColumn = previousRowId
        )
      }
    previousRowId != null && currentRowId == null && to.columns.none(ColumnStructure::isRowIdAlias) -> to
      .rowIdPseudoColumn()
      ?.let { destination ->
        RowIdCopy(
          destination = destination,
          source = quoteSqlIdentifier(previousRowId.name),
          sourceColumn = previousRowId
        )
      }
    else -> null
  }
}

private fun TableStructure.rowIdSource(rowIdColumn: ColumnStructure?) = rowIdColumn
  ?.name
  ?.let(::quoteSqlIdentifier)
  ?: rowIdPseudoColumn()

private fun TableStructure.rowIdPseudoColumn() = ROW_ID_PSEUDO_COLUMNS
  .takeUnless { isWithoutRowId }
  ?.firstOrNull { pseudoColumn -> columns.none { it.lookupName == pseudoColumn } }

private fun ColumnStructure.missingReferenceCondition() = cascadeReference()?.let { reference ->
  val column = quoteSqlIdentifier(name)
  val referencedColumn = quoteSqlIdentifier(reference.column)
  val storedKeys = when (sqlType) {
    INTEGER.name -> ""
    else -> " WHERE $referencedColumn IS NOT NULL"
  }
  "$column IS NOT NULL AND $column NOT IN " +
      "(SELECT $referencedColumn FROM ${quoteSqlIdentifier(reference.table)}$storedKeys)"
}

private val ColumnStructure.isRowIdAlias get() = id && sqlType == INTEGER.name

private val ColumnStructure.lookupName get() = name.normalizedSqlIdentifier()

internal data class TableMigrationPlan(
  val prerequisiteNewTables: List<TableSnapshot>,
  val batchedPrerequisiteNewTables: List<TableSnapshot>,
  val simpleRenames: List<TableRename>,
  val directRebuilds: List<TableChange>,
  val batchedCopyGroups: List<List<TableChange>>,
  val dropGroups: List<List<TableSnapshot>>,
  val removedTables: List<TableSnapshot>,
  val remainingNewTables: List<TableSnapshot>,
  val indexDrops: List<IndexSnapshot>,
  val indexCreates: List<IndexSnapshot>,
  val fullTextDrops: List<FullTextIndexStructure>,
  val fullTextCreates: List<FullTextIndexStructure>
) {
  val batchedRebuilds = batchedCopyGroups.flatten()
}
