package com.siimkinks.sqlitemagic.manager

internal fun migrationWarnings(
  diff: SchemaDiff,
  plan: TableMigrationPlan
): List<String> {
  val previousTables = diff.transitions.map(TableTransition::previous) + diff.removedTables
  val cascades = ForeignKeyGraph(
    tableNames = previousTables.map(TableSnapshot::name),
    referencesByTableName = previousTables.associate { table ->
      table.name to table.structure.normalizedReferencedTableNames()
    }
  )
  val previousTableNames = diff.renamedTables.entries.associate { (currentName, previousName) ->
    currentName.normalizedSqlIdentifier() to previousName.normalizedSqlIdentifier()
  }
  val rebuilds = plan.directRebuilds + plan.batchedRebuilds
  val replacedIdNames = rebuilds
    .mapNotNull { change ->
      change.replacedId?.let { id ->
        ColumnReference(
          table = change.to.name,
          column = id.current.name
        ).normalized() to id.previous.name.normalizedSqlIdentifier()
      }
    }
    .toMap()
  val tableChangeWarnings = rebuilds.flatMap { change ->
    change.dataLossWarnings(
      cascadeSuffix = cascades
        .cascadeSuffix(
          tableName = change.from.name,
          removedTableNames = diff.removedTableNames
        )
        .orEmpty(),
      previousTableNames = previousTableNames,
      replacedIdNames = replacedIdNames
    )
  }
  val droppedTableWarnings = plan.removedTables.map { table ->
    droppedTableWarning(
      tableName = table.name,
      renameCandidates = diff.renameCandidates[table.name].orEmpty()
    )
  }
  val droppedFullTextIndexNames = plan.fullTextDrops.mapTo(destination = hashSetOf()) {
    it.name.normalizedSqlIdentifier()
  }
  val createdFullTextIndexNames = plan.fullTextCreates.mapTo(destination = hashSetOf()) {
    it.name.normalizedSqlIdentifier()
  }
  val currentTableNames = previousTableNames.entries.associate { (currentName, previousName) ->
    previousName to currentName
  }
  val tablesWithReplacedFullTextIndices = plan.fullTextDrops
    .filterNot { it.name.normalizedSqlIdentifier() in createdFullTextIndexNames }
    .mapTo(destination = hashSetOf()) { index ->
      val tableName = index.forTable.normalizedSqlIdentifier()
      currentTableNames[tableName] ?: tableName
    }
  val fullTextRebuildWarnings = plan.fullTextCreates.mapNotNull { index ->
    val rebuild = "Migration rebuilds full-text index ${index.name} from all rows of ${index.forTable}"
    val replacesIndex = index.name.normalizedSqlIdentifier() in droppedFullTextIndexNames ||
        index.forTable.normalizedSqlIdentifier() in tablesWithReplacedFullTextIndices
    when {
      replacesIndex -> "$rebuild and loses the settings of the index it replaces, such as 'automerge' or " +
          "FTS5 'rank' set through raw SQL. Re-apply them at the end of the migration SQL."
      index.forTable in diff.newTableNames -> null
      else -> "$rebuild."
    }
  }
  return tableChangeWarnings + droppedTableWarnings + fullTextRebuildWarnings
}

private fun ForeignKeyGraph.cascadeSuffix(
  tableName: String,
  removedTableNames: Set<String>
) = transitiveDependents(tableName)
  .minus(removedTableNames)
  .takeIf(Set<String>::isNotEmpty)
  ?.let { "; ON DELETE CASCADE also deletes their dependent rows in ${it.joinToString()}" }

private fun TableChange.dataLossWarnings(
  cascadeSuffix: String,
  previousTableNames: Map<String, String>,
  replacedIdNames: Map<ColumnReference, String>
) = when {
  valueCopies.isEmpty() -> listOf(
    "Migration deletes all rows of ${from.name} because none of its column(s) remain: " +
        "${droppedColumns.columnNames()}$cascadeSuffix. Edit the migration SQL to keep them."
  )
  !copiesRows -> listOf(
    "Migration deletes all rows of ${from.name} because existing rows have no value for its new column(s): " +
        "${columnsWithoutValue.columnNames()}$cascadeSuffix. Edit the migration SQL to keep them."
  )
  else -> listOfNotNull(
    rowDeletionWarning(
      columns = nullRowColumns,
      condition = "NOT NULL column(s) without a default hold NULL",
      cascadeSuffix = cascadeSuffix
    ),
    rowDeletionWarning(
      columns = valueCopies
        .filter { copy ->
          copy.gainsReference(
            previousTableNames = previousTableNames,
            replacedIdNames = replacedIdNames
          )
        }
        .map(ColumnCopy::previous),
      condition = "ON DELETE CASCADE column(s) reference missing rows",
      cascadeSuffix = cascadeSuffix
    ),
    rowDeletionWarning(
      columns = copiedColumns
        .filter(ColumnCopy::defaultsNullReference)
        .map(ColumnCopy::previous),
      condition = "NULL in NOT NULL ON DELETE CASCADE column(s) becomes a default that references a missing row",
      cascadeSuffix = cascadeSuffix
    ),
    rowDeletionWarning(
      columns = filledReferences,
      condition = "new ON DELETE CASCADE column(s) get a value that references a missing row",
      cascadeSuffix = cascadeSuffix
    ),
    implicitDefaultWarning(),
    discardedColumns
      .takeIf(List<ColumnStructure>::isNotEmpty)
      ?.let { columns ->
        "Migration drops column(s) of ${from.name} with their data: ${columns.columnNames()}. " +
            "Edit the migration SQL to keep it."
      }
  )
}

private fun TableChange.rowDeletionWarning(
  columns: List<ColumnStructure>,
  condition: String,
  cascadeSuffix: String
) = columns
  .takeIf(List<ColumnStructure>::isNotEmpty)
  ?.let {
    "Migration deletes rows of ${from.name} whose $condition: ${it.columnNames()}$cascadeSuffix. " +
        "Edit the migration SQL to keep them."
  }

private fun TableChange.implicitDefaultWarning() = transformedImplicitDefaultColumns
  .takeIf(List<ColumnStructure>::isNotEmpty)
  ?.let { columns ->
    "Migration fills existing rows of ${from.name} with the implicit default of transformed column(s): " +
        "${columns.joinToString { "${it.name} (${it.notNullDefault})" }}. " +
        "Set @Column(defaultValue) to a value their transformer decodes, or edit the migration SQL."
  }

private fun ColumnCopy.gainsReference(
  previousTableNames: Map<String, String>,
  replacedIdNames: Map<ColumnReference, String>
): Boolean {
  val reference = current
    .cascadeReference()
    ?.normalized()
    ?: return false
  val carriedReference = ColumnReference(
    table = previousTableNames[reference.table] ?: reference.table,
    column = replacedIdNames[reference] ?: reference.column
  )
  return previous
    .cascadeReference()
    ?.normalized() != carriedReference
}

private fun droppedTableWarning(
  tableName: String,
  renameCandidates: List<String>
) = when {
  renameCandidates.isEmpty() -> "Migration drops table $tableName with its rows. Edit the migration SQL to keep them."
  else -> "Migration drops table $tableName with its rows; if it was renamed to " +
      "${renameCandidates.joinToString(separator = " or ")}, edit the migration SQL to keep them."
}

private fun List<ColumnStructure>.columnNames() = joinToString(transform = ColumnStructure::name)
