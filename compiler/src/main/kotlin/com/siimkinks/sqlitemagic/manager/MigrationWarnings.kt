package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.migration.SchemaForeignKey

internal fun migrationWarnings(
  diff: SchemaDiff,
  plan: TableMigrationPlan
): List<String> {
  val previousTableNames = diff.renamedTables.entries.associate { (currentName, previousName) ->
    currentName.normalizedSqlIdentifier() to previousName.normalizedSqlIdentifier()
  }
  val rebuilds = plan.directRebuilds + plan.batchedRebuilds
  val replacedIdNames = rebuilds
    .mapNotNull { change ->
      change.replacedId?.let { id ->
        ReferencedColumn(
          table = change.to.name.normalizedSqlIdentifier(),
          column = id.current.lookupName
        ) to id.previous.lookupName
      }
    }
    .toMap()
  val dependents = rebuilds
    .filter(TableChange::copiesRows)
    .flatMap { change -> change.references.map { it.foreignKey.normalizedReferencedTable to (change to it) } }
    .groupBy(
      keySelector = { (tableName, _) -> tableName },
      valueTransform = { (_, dependent) -> dependent }
    )
  val tableChangeWarnings = rebuilds.flatMap { change ->
    change.dataLossWarnings(
      dependentSuffix = change.dependentSuffix(dependents),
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

private data class ReferencedColumn(
  val table: String,
  val column: String
)

private fun TableChange.dependentSuffix(dependents: Map<String, List<Pair<TableChange, TableReference>>>): String {
  val deletedFrom = linkedSetOf<String>()
  val clearedIn = linkedSetOf<String>()
  val pending = ArrayDeque(listOf(this))
  while (pending.isNotEmpty()) {
    dependents[pending.removeFirst().to.name.normalizedSqlIdentifier()]
      .orEmpty()
      .forEach { (dependent, reference) ->
        when {
          !reference.deletesRows -> clearedIn += dependent.from.name
          deletedFrom.add(dependent.from.name) -> pending += dependent
        }
      }
  }
  val effects = listOfNotNull(
    deletedFrom
      .takeIf(Set<String>::isNotEmpty)
      ?.let { "deletes their dependent rows in ${it.joinToString()}" },
    clearedIn
      .takeIf(Set<String>::isNotEmpty)
      ?.let { "clears the references to them in ${it.joinToString()}" }
  )
  return when {
    effects.isEmpty() -> ""
    else -> "; this also ${effects.joinToString(separator = " and ")}"
  }
}

private fun TableChange.dataLossWarnings(
  dependentSuffix: String,
  previousTableNames: Map<String, String>,
  replacedIdNames: Map<ReferencedColumn, String>
) = when {
  valueCopies.isEmpty() -> listOf(
    "Migration deletes all rows of ${from.name} because none of its column(s) remain: " +
        "${droppedColumns.columnNames()}$dependentSuffix. Edit the migration SQL to keep them."
  )
  !copiesRows -> listOf(
    "Migration deletes all rows of ${from.name} because existing rows have no value for its new column(s): " +
        "${columnsWithoutValue.columnNames()}$dependentSuffix. Edit the migration SQL to keep them."
  )
  else -> listOfNotNull(
    rowDeletionWarning(
      columns = nullRowColumns,
      condition = "NOT NULL column(s) without a default hold NULL",
      dependentSuffix = dependentSuffix
    )
  ) + references.flatMap { reference ->
    missingReferenceWarnings(
      reference = reference,
      dependentSuffix = dependentSuffix,
      previousTableNames = previousTableNames,
      replacedIdNames = replacedIdNames
    )
  } + listOfNotNull(
    implicitDefaultWarning(),
    discardedColumns
      .takeIf(List<ColumnStructure>::isNotEmpty)
      ?.let { columns ->
        "Migration drops column(s) of ${from.name} with their data: ${columns.columnNames()}. " +
            "Edit the migration SQL to keep it."
      }
  )
}

private fun TableChange.missingReferenceWarnings(
  reference: TableReference,
  dependentSuffix: String,
  previousTableNames: Map<String, String>,
  replacedIdNames: Map<ReferencedColumn, String>
): List<String> {
  val copies = reference.columns.mapNotNull { column -> valueCopies.firstOrNull { it.current == column } }
  val conditions = when {
    copies.size < reference.columns.size -> listOf(
      "new foreign key column(s) get a value that references a missing row"
    )
    else -> listOfNotNull(
      "foreign key column(s) reference missing rows".takeUnless {
        isCarried(
          foreignKey = reference.foreignKey,
          copies = copies,
          previousTableNames = previousTableNames,
          replacedIdNames = replacedIdNames
        )
      },
      "NULL in NOT NULL foreign key column(s) becomes a default that references a missing row"
        .takeIf { copies.any(ColumnCopy::defaultsNull) }
    )
  }
  return conditions.mapNotNull { condition ->
    when {
      reference.deletesRows -> rowDeletionWarning(
        columns = reference.columns.map { column -> copies.firstOrNull { it.current == column }?.previous ?: column },
        condition = condition,
        dependentSuffix = dependentSuffix
      )
      else -> "Migration sets ${reference.clearedColumns.columnNames()} of ${from.name} to NULL in rows whose " +
          "$condition: ${reference.columns.columnNames()}. Edit the migration SQL to keep the value."
    }
  }
}

private fun TableChange.rowDeletionWarning(
  columns: List<ColumnStructure>,
  condition: String,
  dependentSuffix: String
) = columns
  .takeIf(List<ColumnStructure>::isNotEmpty)
  ?.let {
    "Migration deletes rows of ${from.name} whose $condition: ${it.columnNames()}$dependentSuffix. " +
        "Edit the migration SQL to keep them."
  }

private fun TableChange.implicitDefaultWarning() = transformedImplicitDefaultColumns
  .takeIf(List<ColumnStructure>::isNotEmpty)
  ?.let { columns ->
    "Migration fills existing rows of ${from.name} with the implicit default of transformed column(s): " +
        "${columns.joinToString { "${it.name} (${it.notNullDefault})" }}. " +
        "Set @Column(defaultValue) to a value their transformer decodes, or edit the migration SQL."
  }

private fun TableChange.isCarried(
  foreignKey: SchemaForeignKey,
  copies: List<ColumnCopy>,
  previousTableNames: Map<String, String>,
  replacedIdNames: Map<ReferencedColumn, String>
): Boolean {
  val currentTable = foreignKey.normalizedReferencedTable
  val previousTable = previousTableNames[currentTable] ?: currentTable
  val previousKeysByColumn = copies.zip(foreignKey.referencedColumns).associate { (copy, key) ->
    val referencedColumn = ReferencedColumn(
      table = currentTable,
      column = key.normalizedSqlIdentifier()
    )
    copy.previous.lookupName to (replacedIdNames[referencedColumn] ?: referencedColumn.column)
  }
  return from.structure.foreignKeys.any { previous ->
    previous.normalizedReferencedTable == previousTable &&
        previous.normalizedKeysByColumn() == previousKeysByColumn
  }
}

private fun SchemaForeignKey.normalizedKeysByColumn() = columns.zip(referencedColumns).associate { (column, key) ->
  column.normalizedSqlIdentifier() to key.normalizedSqlIdentifier()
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
