package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.manager.TableMigrationOperation.APPEND_COLUMNS
import com.siimkinks.sqlitemagic.manager.TableMigrationOperation.REBUILD
import com.siimkinks.sqlitemagic.utils.quoteSqlIdentifier
import com.siimkinks.sqlitemagic.utils.quoteSqlLiteral

internal object MigrationSqlRenderer {
  fun render(
    diff: SchemaDiff,
    plan: TableMigrationPlan
  ): List<String> {
    val migrationStatements = arrayListOf<String>()
    val usedTemporaryNames = mutableSetOf<String>().apply {
      addAll(diff.previousTableNames)
      diff.currentTables.forEach { add(it.name) }
      diff.previousIndices.forEach { add(it.name) }
      diff.currentIndices.forEach { add(it.name) }
      (diff.previousFullTextIndices + diff.currentFullTextIndices).forEach { index ->
        add(index.name)
        addAll(index.shadowTables)
      }
    }
    plan.fullTextDrops.forEach { index ->
      index.triggers.keys.mapTo(
        destination = migrationStatements,
        transform = ::dropFullTextTriggerSql
      )
      migrationStatements += dropFullTextTableSql(index.name)
    }
    plan.indexDrops.forEach { index ->
      migrationStatements += dropMainSchemaIndexSql(index.name)
    }
    createNewTables(
      names = plan.prerequisiteNewTables,
      migrationStatements = migrationStatements
    )
    plan.simpleRenames.forEach { rename ->
      migrationStatements += "ALTER TABLE ${quoteSqlIdentifier(rename.previousName)} " +
          "RENAME TO ${quoteSqlIdentifier(rename.currentName)}"
    }
    plan.directRebuilds.forEach { change ->
      change.migrate(
        usedNames = usedTemporaryNames,
        migrationStatements = migrationStatements
      )
    }
    rebuild(
      copyGroups = plan.batchedCopyGroups,
      dropGroups = plan.dropGroups,
      prerequisiteNewTables = plan.batchedPrerequisiteNewTables,
      usedNames = usedTemporaryNames,
      migrationStatements = migrationStatements
    )
    createNewTables(
      names = plan.remainingNewTables,
      migrationStatements = migrationStatements
    )
    plan.indexCreates.forEach { index ->
      migrationStatements += index.structure.indexSql
    }
    plan.fullTextCreates.forEach { index ->
      migrationStatements += index.tableSql
      migrationStatements += index.triggers.values
      migrationStatements += index.fillSql()
    }
    return migrationStatements
  }

  private fun TableChange.migrate(
    usedNames: MutableSet<String>,
    migrationStatements: MutableList<String>
  ) {
    when (operation) {
      APPEND_COLUMNS -> to.structure.columns
        .asSequence()
        .drop(from.structure.columns.size)
        .forEach { column ->
          migrationStatements += "ALTER TABLE ${quoteSqlIdentifier(to.structure.name)} ADD COLUMN ${column.schema}"
        }
      REBUILD -> {
        rebuild(
          copyGroups = listOf(listOf(this)),
          dropGroups = listOf(listOf(from)),
          prerequisiteNewTables = emptyList(),
          usedNames = usedNames,
          migrationStatements = migrationStatements
        )
      }
    }
  }

  private fun rebuild(
    copyGroups: List<List<TableChange>>,
    dropGroups: List<List<TableSnapshot>>,
    prerequisiteNewTables: List<TableSnapshot>,
    usedNames: MutableSet<String>,
    migrationStatements: MutableList<String>
  ) {
    val changes = copyGroups.flatten()
    val temporaryTableNames = changes.associate { change ->
      change.from.name to temporaryName(
        name = change.to.name,
        usedNames = usedNames
      )
    }
    changes.forEach { change ->
      change
        .rowDeletion()
        ?.let(migrationStatements::add)
      migrationStatements += "ALTER TABLE ${quoteSqlIdentifier(change.from.name)} " +
          "RENAME TO ${quoteSqlIdentifier(temporaryTableNames.getValue(change.from.name))}"
    }
    createNewTables(
      names = prerequisiteNewTables,
      migrationStatements = migrationStatements
    )
    changes.forEach { change ->
      val table = change.to.structure
      migrationStatements += table.schema
      if (table.columns.any(ColumnStructure::autoIncrement)) {
        migrationStatements += "UPDATE main.sqlite_sequence SET name = ${quoteSqlLiteral(table.name)} " +
            "WHERE name = ${quoteSqlLiteral(temporaryTableNames.getValue(change.from.name))}"
      }
    }
    copyGroups.forEach { group ->
      val temporaryIndexNames = indexMutualReferences(
        tables = group.map { it.to.structure },
        storedNames = emptyMap(),
        usedNames = usedNames,
        migrationStatements = migrationStatements
      )
      group.mapNotNullTo(destination = migrationStatements) { change ->
        change.rowCopy(temporaryTableNames.getValue(change.from.name))
      }
      group.mapNotNullTo(destination = migrationStatements) { it.missingReferenceDeletion() }
      temporaryIndexNames.mapTo(
        destination = migrationStatements,
        transform = ::dropMainSchemaIndexSql
      )
    }
    fun storedName(table: TableSnapshot) = quoteSqlIdentifier(temporaryTableNames[table.name] ?: table.name)
    dropGroups.forEach { group ->
      group
        .map(TableSnapshot::structure)
        .mutualReferences()
        .filterNot { (_, column) -> column.notNull || column.id }
        .mapTo(destination = migrationStatements) { (table, column) ->
          val name = quoteSqlIdentifier(column.name)
          "UPDATE ${quoteSqlIdentifier(temporaryTableNames[table.name] ?: table.name)} SET $name = NULL " +
              "WHERE $name IS NOT NULL"
        }
      indexMutualReferences(
        tables = group.map(TableSnapshot::structure),
        storedNames = temporaryTableNames,
        usedNames = usedNames,
        migrationStatements = migrationStatements
      )
      group
        .dropLast(1)
        .forEach { table ->
          val keyColumn = table.structure.columns.first(ColumnStructure::id)
          migrationStatements += "DROP TABLE IF EXISTS ${storedName(table)}"
          migrationStatements += "CREATE TABLE ${storedName(table)} (${quoteSqlIdentifier(keyColumn.name)} PRIMARY KEY)"
        }
      group
        .asReversed()
        .mapTo(destination = migrationStatements) { "DROP TABLE IF EXISTS ${storedName(it)}" }
    }
  }

  private fun indexMutualReferences(
    tables: List<TableStructure>,
    storedNames: Map<String, String>,
    usedNames: MutableSet<String>,
    migrationStatements: MutableList<String>
  ) = tables
    .mutualReferences()
    .map { (table, column) ->
      val storedName = storedNames[table.name] ?: table.name
      temporaryName(
        name = "${storedName}_${column.name}",
        usedNames = usedNames
      ).also { indexName ->
        migrationStatements += "CREATE INDEX ${quoteSqlIdentifier(indexName)} " +
            "ON ${quoteSqlIdentifier(storedName)} (${quoteSqlIdentifier(column.name)})"
      }
    }

  private fun List<TableStructure>.mutualReferences(): List<Pair<TableStructure, ColumnStructure>> {
    val tableNames = mapTo(destination = hashSetOf()) { it.name.normalizedSqlIdentifier() }
    return flatMap { table ->
      table.columns
        .filter { column ->
          column
            .cascadeReference()
            ?.normalized()
            ?.table in tableNames
        }
        .map(table::to)
    }
  }

  private fun TableChange.rowDeletion() = when {
    !copiesRows -> "DELETE FROM ${quoteSqlIdentifier(from.name)}"
    nullRowColumns.isNotEmpty() -> "DELETE FROM ${quoteSqlIdentifier(from.name)} WHERE " +
        nullRowColumns.joinToString(separator = " OR ") { "${quoteSqlIdentifier(it.name)} IS NULL" }
    else -> null
  }

  private fun TableChange.rowCopy(temporaryTableName: String) = when {
    !copiesRows -> null
    else -> {
      val destinationColumnNames = listOfNotNull(rowIdCopy?.destination)
        .plus(valueCopies.map { quoteSqlIdentifier(it.current.name) })
        .joinToString(separator = ",")
      val sourceValues = listOfNotNull(rowIdCopy?.source)
        .plus(valueCopies.map(ColumnCopy::sourceValue))
        .joinToString(separator = ",")
      "INSERT INTO ${quoteSqlIdentifier(to.structure.name)} ($destinationColumnNames) SELECT $sourceValues " +
          "FROM ${quoteSqlIdentifier(temporaryTableName)}"
    }
  }

  private fun TableChange.missingReferenceDeletion() = when {
    !copiesRows || missingReferenceConditions.isEmpty() -> null
    missingReferenceConditions.size == 1 ->
      "DELETE FROM ${quoteSqlIdentifier(to.structure.name)} WHERE ${missingReferenceConditions.single()}"
    else -> missingReferenceConditions.joinToString(
      separator = " OR ",
      prefix = "DELETE FROM ${quoteSqlIdentifier(to.structure.name)} WHERE "
    ) { "($it)" }
  }

  private fun createNewTables(
    names: Iterable<TableSnapshot>,
    migrationStatements: MutableList<String>
  ) = names
    .asSequence()
    .map(TableSnapshot::structure)
    .map(TableStructure::schema)
    .forEach(migrationStatements::add)

  private fun temporaryName(
    name: String,
    usedNames: MutableSet<String>
  ): String {
    var temporaryName = "${name}_"
    while (usedNames.any { it.normalizedSqlIdentifier() == temporaryName.normalizedSqlIdentifier() }) {
      temporaryName += "_"
    }
    usedNames += temporaryName
    return temporaryName
  }
}
