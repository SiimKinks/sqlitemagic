package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.manager.TableMigrationOperation.APPEND_COLUMNS
import com.siimkinks.sqlitemagic.manager.TableMigrationOperation.REBUILD
import com.siimkinks.sqlitemagic.migration.SchemaForeignKey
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
    val previousTables = diff.transitions.map(TableTransition::previous) + diff.removedTables
    val previousKeyTableNames = previousTables
      .map(TableSnapshot::structure)
      .indexedKeys()
      .mapTo(destination = hashSetOf()) { it.table.name }
    fun mayIndexKey(index: IndexSnapshot) = index.structure.isUnique &&
        index.structure.forTable in previousKeyTableNames
    val (keyIndexDrops, indexDrops) = plan.indexDrops.partition(::mayIndexKey)
    val disposableIndices = diff.previousIndices.filterNot(::mayIndexKey)
    indexDrops.forEach { index ->
      migrationStatements += dropMainSchemaIndexSql(index.name)
    }
    createNewTables(
      tables = plan.prerequisiteNewTables,
      migrationStatements = migrationStatements
    )
    plan.simpleRenames.forEach { rename ->
      migrationStatements += "ALTER TABLE ${quoteSqlIdentifier(rename.previousName)} " +
          "RENAME TO ${quoteSqlIdentifier(rename.currentName)}"
    }
    val tablesWithNewKeys = plan.indexCreates
      .map(IndexSnapshot::structure)
      .filter(IndexStructure::isUnique)
      .mapTo(destination = hashSetOf()) { it.forTable.normalizedSqlIdentifier() }
    val missingKeys = diff.currentTables
      .map(TableSnapshot::structure)
      .indexedKeys()
      .filter { it.table.name.normalizedSqlIdentifier() in tablesWithNewKeys }
    plan.directRebuilds.forEach { change ->
      change.migrate(
        missingKeys = missingKeys,
        disposableIndices = disposableIndices,
        usedNames = usedTemporaryNames,
        migrationStatements = migrationStatements
      )
    }
    rebuild(
      copyGroups = plan.batchedCopyGroups,
      dropGroups = plan.dropGroups,
      prerequisiteNewTables = plan.batchedPrerequisiteNewTables,
      missingKeys = missingKeys,
      disposableIndices = disposableIndices,
      usedNames = usedTemporaryNames,
      migrationStatements = migrationStatements
    )
    createNewTables(
      tables = plan.remainingNewTables,
      migrationStatements = migrationStatements
    )
    keyIndexDrops.forEach { index ->
      migrationStatements += dropMainSchemaIndexSql(index.name)
    }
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
    missingKeys: List<ReferencedKey>,
    disposableIndices: List<IndexSnapshot>,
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
          missingKeys = missingKeys,
          disposableIndices = disposableIndices,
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
    missingKeys: List<ReferencedKey>,
    disposableIndices: List<IndexSnapshot>,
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
      migrationStatements += "ALTER TABLE ${quoteSqlIdentifier(change.from.name)} " +
          "RENAME TO ${quoteSqlIdentifier(temporaryTableNames.getValue(change.from.name))}"
    }
    createNewTables(
      tables = prerequisiteNewTables,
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
    val writtenTableNames = changes.flatMapTo(destination = hashSetOf()) { change ->
      change.to.structure.normalizedReferencedTableNames() + change.to.name.normalizedSqlIdentifier()
    }
    val keyIndexNames = missingKeys
      .filter { it.table.name.normalizedSqlIdentifier() in writtenTableNames }
      .map { key ->
        createTemporaryIndex(
          type = "UNIQUE INDEX",
          tableName = key.table.name,
          columns = key.columns,
          usedNames = usedNames,
          migrationStatements = migrationStatements
        )
      }
    copyGroups.forEach { group ->
      val temporaryIndexNames = indexMutualReferences(
        tables = group.map { it.to.structure },
        storedNames = emptyMap(),
        usedNames = usedNames,
        migrationStatements = migrationStatements
      )
      val copiedChanges = arrayListOf<TableChange>()
      group
        .groupedReferencesFirst(
          name = { it.to.name },
          references = TableChange::requiredReferences
        )
        .forEach { changes ->
          val copies = changes
            .filter(TableChange::copiesRows)
            .map { change ->
              change.rowCopy(
                sourceName = temporaryTableNames.getValue(change.from.name),
                tablesCopiedTogether = changes.mapTo(destination = hashSetOf()) { it.to.name.normalizedSqlIdentifier() }
              )
            }
          copies.forEach { copy ->
            copy.copyRows(
              usedNames = usedNames,
              migrationStatements = migrationStatements
            )
          }
          copiedChanges += copies.map(RowCopy::change)
          copies.flatMapTo(destination = migrationStatements) { parent ->
            copiedChanges.flatMap { it.deletedReferenceClearings(parent) }
          }
          copies.mapNotNullTo(destination = migrationStatements) { it.missingReferenceDeletion() }
        }
      copiedChanges.flatMapTo(destination = migrationStatements) { it.missingReferenceClearings() }
      temporaryIndexNames.mapTo(
        destination = migrationStatements,
        transform = ::dropMainSchemaIndexSql
      )
    }
    fun storedName(tableName: String) = quoteSqlIdentifier(temporaryTableNames[tableName] ?: tableName)
    dropGroups.forEach { dropGroup ->
      val group = dropGroup
        .groupedReferencesFirst(
          name = TableSnapshot::name,
          references = { it.structure.requiredReferences() }
        )
        .flatten()
        .asReversed()
      val tables = group.map(TableSnapshot::structure)
      val mutualReferences = tables.mutualReferences()
      val rebuiltReferencingTableNames = mutualReferences
        .map { (table, _) -> table.name }
        .filterTo(
          destination = hashSetOf(),
          predicate = temporaryTableNames::contains
        )
      disposableIndices
        .filter { it.structure.forTable in rebuiltReferencingTableNames }
        .mapTo(destination = migrationStatements) { dropMainSchemaIndexSql(it.name) }
      mutualReferences
        .mapNotNull { (table, foreignKey) -> table.nullableColumn(foreignKey)?.let { table.name to it.name } }
        .distinct()
        .groupBy(
          keySelector = { (tableName, _) -> tableName },
          valueTransform = { (_, columnName) -> quoteSqlIdentifier(columnName) }
        )
        .mapTo(destination = migrationStatements) { (tableName, columns) ->
          "UPDATE ${storedName(tableName)} SET " +
              columns.joinToString { "$it = NULL" } +
              " WHERE ${columns.joinToString(separator = " OR ") { "$it IS NOT NULL" }}"
        }
      indexMutualReferences(
        tables = tables,
        storedNames = temporaryTableNames,
        usedNames = usedNames,
        migrationStatements = migrationStatements
      )
      group
        .dropLast(1)
        .forEach { table ->
          val normalizedName = table.name.normalizedSqlIdentifier()
          val keys = mutualReferences
            .map { (_, foreignKey) -> foreignKey }
            .filter { it.normalizedReferencedTable == normalizedName }
            .map(SchemaForeignKey::referencedColumns)
            .distinct()
          val columns = keys
            .flatten()
            .distinct()
            .map(::quoteSqlIdentifier)
          val constraints = keys.map { "UNIQUE (${it.quotedNames()})" }
          migrationStatements += "DROP TABLE IF EXISTS ${storedName(table.name)}"
          migrationStatements += "CREATE TABLE ${storedName(table.name)} (${(columns + constraints).joinToString()})"
        }
      group
        .asReversed()
        .mapTo(destination = migrationStatements) { "DROP TABLE IF EXISTS ${storedName(it.name)}" }
    }
    keyIndexNames.mapTo(
      destination = migrationStatements,
      transform = ::dropMainSchemaIndexSql
    )
  }

  private fun indexMutualReferences(
    tables: List<TableStructure>,
    storedNames: Map<String, String>,
    usedNames: MutableSet<String>,
    migrationStatements: MutableList<String>
  ) = tables
    .mutualReferences()
    .map { (table, foreignKey) ->
      createTemporaryIndex(
        type = "INDEX",
        tableName = storedNames[table.name] ?: table.name,
        columns = foreignKey.columns,
        usedNames = usedNames,
        migrationStatements = migrationStatements
      )
    }

  private fun createTemporaryIndex(
    type: String,
    tableName: String,
    columns: List<String>,
    usedNames: MutableSet<String>,
    migrationStatements: MutableList<String>
  ) = temporaryName(
    name = "${tableName}_${columns.joinToString(separator = "_")}",
    usedNames = usedNames
  ).also { indexName ->
    migrationStatements += "CREATE $type ${quoteSqlIdentifier(indexName)} " +
        "ON ${quoteSqlIdentifier(tableName)} (${columns.quotedNames()})"
  }

  private fun List<TableStructure>.mutualReferences(): List<Pair<TableStructure, SchemaForeignKey>> {
    val tableNames = mapTo(destination = hashSetOf()) { it.name.normalizedSqlIdentifier() }
    return flatMap { table ->
      table.foreignKeys
        .filter { it.normalizedReferencedTable in tableNames }
        .map(table::to)
    }
  }

  private fun TableChange.rowCopy(
    sourceName: String,
    tablesCopiedTogether: Set<String>
  ): RowCopy {
    val valueCopiesByName = valueCopies.associateBy { it.current.lookupName }
    val copiedReferences = references.filter { reference ->
      reference.deletesRows && reference.columns.all { it.lookupName in valueCopiesByName }
    }
    val checkedReferences = copiedReferences.filter {
      it.foreignKey.normalizedReferencedTable !in tablesCopiedTogether
    }
    val conditions = nullRowColumns.map { "${quoteSqlIdentifier(it.name)} IS NOT NULL" } +
        checkedReferences.map { reference ->
          presentCondition(
            rows = sourceName,
            rowValues = reference.columns.map { valueCopiesByName.getValue(it.lookupName).sourceValue(sourceName) },
            parentTable = reference.foreignKey.referencedTable,
            parentColumns = reference.foreignKey.referencedColumns
          )
        }
    return RowCopy(
      change = this,
      sourceName = sourceName,
      conditions = conditions,
      checkedReferences = checkedReferences,
      selfReferences = when {
        tablesCopiedTogether.size == 1 -> selfReferences(
          references = copiedReferences - checkedReferences,
          valueCopiesByName = valueCopiesByName
        )?.takeIf { conditions.isNotEmpty() || it.mayMissRowsIn(from.structure) }
        else -> null
      }
    )
  }

  private fun selfReferences(
    references: List<TableReference>,
    valueCopiesByName: Map<String, ColumnCopy>
  ): SelfReferences? {
    val key = references
      .map { it.foreignKey.referencedColumns.normalizedNames() }
      .distinct()
      .singleOrNull()
      ?.singleOrNull()
      ?.let(valueCopiesByName::get)
      ?.previous
      ?.takeIf(ColumnStructure::id)
      ?: return null
    return SelfReferences(
      references = references,
      key = key,
      columns = references.map { valueCopiesByName.getValue(it.columns.single().lookupName) }
    )
  }

  private fun RowCopy.copyRows(
    usedNames: MutableSet<String>,
    migrationStatements: MutableList<String>
  ) {
    val copiedConditions = conditions + selfReferences?.presentConditions(sourceName).orEmpty()
    val leftOutTableName = selfReferences?.let {
      leftOutRows(
        selfReferences = it,
        copiedConditions = copiedConditions,
        usedNames = usedNames,
        migrationStatements = migrationStatements
      )
    }
    val leftOutConditions = leftOutTableName
      ?.let { tableName ->
        selfReferences.keptConditions(
          sourceName = sourceName,
          leftOutTableName = tableName
        )
      }
      .orEmpty()
    val destinationColumnNames = listOfNotNull(change.rowIdCopy?.destination)
      .plus(change.valueCopies.map { quoteSqlIdentifier(it.current.name) })
      .joinToString(separator = ",")
    val sourceValues = listOfNotNull(change.rowIdCopy?.source)
      .plus(change.valueCopies.map(ColumnCopy::sourceValue))
      .joinToString(separator = ",")
    val rowConditions = copiedConditions + leftOutConditions
    val rows = when {
      rowConditions.isEmpty() -> ""
      else -> rowConditions.joinToString(
        separator = " AND ",
        prefix = " WHERE "
      )
    }
    migrationStatements += "INSERT INTO ${quoteSqlIdentifier(change.to.name)} ($destinationColumnNames) " +
        "SELECT $sourceValues FROM ${quoteSqlIdentifier(sourceName)}$rows"
    leftOutTableName?.let { migrationStatements += "DROP TABLE ${quoteSqlIdentifier(it)}" }
  }

  private fun SelfReferences.presentConditions(sourceName: String) = columns.map { column ->
    presentCondition(
      rows = sourceName,
      rowValues = listOf(column.sourceValue(sourceName)),
      parentTable = sourceName,
      parentColumns = listOf(key.name)
    )
  }

  private fun SelfReferences.keptConditions(
    sourceName: String,
    leftOutTableName: String
  ) = columns.map { column ->
    "NOT EXISTS (SELECT 1 FROM ${quoteSqlIdentifier(leftOutTableName)} " +
        "WHERE ${qualifiedName(leftOutTableName, key.name)} = +${column.sourceValue(sourceName)})"
  }

  private fun RowCopy.leftOutRows(
    selfReferences: SelfReferences,
    copiedConditions: List<String>,
    usedNames: MutableSet<String>,
    migrationStatements: MutableList<String>
  ): String {
    val tableName = temporaryName(
      name = "${change.to.name}_left_out",
      usedNames = usedNames
    )
    val table = quoteSqlIdentifier(tableName)
    val source = quoteSqlIdentifier(sourceName)
    val key = quoteSqlIdentifier(selfReferences.key.name)
    val dependentRows = "${sourceName}_dependent"
    val parentKey = "${selfReferences.key.name}_parent"
    val dependentQuery = selfReferences.columns.joinToString(separator = " UNION ALL ") { column ->
      "SELECT $key, ${column.sourceValue()} AS ${quoteSqlIdentifier(parentKey)} FROM $source"
    }
    migrationStatements += "CREATE TABLE $table ($key ${selfReferences.key.sqlType} PRIMARY KEY)"
    migrationStatements += "INSERT INTO $table WITH RECURSIVE $table ($key) AS (" +
        "SELECT $source.$key FROM $source WHERE NOT (${copiedConditions.joinToString(separator = " AND ")}) " +
        "UNION SELECT ${qualifiedName(dependentRows, selfReferences.key.name)} FROM $table " +
        "CROSS JOIN ($dependentQuery) AS ${quoteSqlIdentifier(dependentRows)} " +
        "ON $table.$key = ${qualifiedName(dependentRows, parentKey)}) SELECT * FROM $table"
    return tableName
  }

  private fun TableChange.deletedReferenceClearings(parent: RowCopy): List<String> {
    val parentName = parent.change.to.name.normalizedSqlIdentifier()
    val deletedParent = parent.missingReferenceCondition(rows = referencedRows(to.name)) ?: return emptyList()
    return references
      .filter { it.foreignKey.normalizedReferencedTable == parentName && !it.deletesRows }
      .map { reference ->
        reference.clearing(
          tableName = to.name,
          condition = reference.condition(
            rows = to.name,
            operator = "EXISTS",
            parentCondition = " AND ($deletedParent)"
          )
        )
      }
  }

  private fun RowCopy.missingReferenceDeletion() = missingReferenceCondition(rows = change.to.name)
    ?.let { "DELETE FROM ${quoteSqlIdentifier(change.to.name)} WHERE $it" }

  private fun TableChange.missingReferenceClearings() = references
    .filterNot(TableReference::deletesRows)
    .map { reference ->
      reference.clearing(
        tableName = to.name,
        condition = reference.missingCondition(rows = to.name)
      )
    }

  private fun RowCopy.missingReferenceCondition(rows: String): String? {
    val conditions = change.references
      .filter(TableReference::deletesRows)
      .minus(checkedReferences + selfReferences?.references.orEmpty())
      .map { it.missingCondition(rows) }
    return when {
      conditions.isEmpty() -> null
      else -> conditions.singleOrNull() ?: conditions.joinToString(separator = " OR ") { "($it)" }
    }
  }

  private fun TableReference.clearing(
    tableName: String,
    condition: String
  ) = "UPDATE ${quoteSqlIdentifier(tableName)} SET " +
      clearedColumns.joinToString { "${quoteSqlIdentifier(it.name)} = NULL" } +
      " WHERE $condition"

  private fun TableReference.missingCondition(rows: String) = condition(
    rows = rows,
    operator = "NOT EXISTS",
    parentCondition = ""
  )

  private fun TableReference.condition(
    rows: String,
    operator: String,
    parentCondition: String
  ): String {
    val rowValues = columns.map { qualifiedName(rows, it.name) }
    val parentQuery = parentQuery(
      rows = rows,
      rowValues = rowValues,
      parentTable = foreignKey.referencedTable,
      parentColumns = foreignKey.referencedColumns
    )
    return rowValues.joinToString(separator = "") { "$it IS NOT NULL AND " } +
        "$operator ($parentQuery$parentCondition)"
  }

  private fun presentCondition(
    rows: String,
    rowValues: List<String>,
    parentTable: String,
    parentColumns: List<String>
  ): String {
    val parentQuery = parentQuery(
      rows = rows,
      rowValues = rowValues,
      parentTable = parentTable,
      parentColumns = parentColumns
    )
    return "(${rowValues.joinToString(separator = "") { "$it IS NULL OR " }}EXISTS ($parentQuery))"
  }

  private fun parentQuery(
    rows: String,
    rowValues: List<String>,
    parentTable: String,
    parentColumns: List<String>
  ): String {
    val parentRows = referencedRows(rows)
    val sameKey = parentColumns
      .zip(rowValues)
      .joinToString(separator = " AND ") { (key, value) -> "${qualifiedName(parentRows, key)} = +$value" }
    return "SELECT 1 FROM ${quoteSqlIdentifier(parentTable)} AS ${quoteSqlIdentifier(parentRows)} WHERE $sameKey"
  }

  private fun qualifiedName(
    tableName: String,
    columnName: String
  ) = "${quoteSqlIdentifier(tableName)}.${quoteSqlIdentifier(columnName)}"

  private fun referencedRows(rows: String) = "${rows}_parent"

  private fun List<String>.quotedNames() = joinToString(transform = ::quoteSqlIdentifier)

  private fun createNewTables(
    tables: List<TableSnapshot>,
    migrationStatements: MutableList<String>
  ) = tables.forEach { migrationStatements += it.structure.schema }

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

private val IndexStructure.isUnique get() = indexSql.startsWith("CREATE UNIQUE")

private fun TableChange.requiredReferences() = references
  .filter(TableReference::deletesRows)
  .mapTo(destination = linkedSetOf()) { it.foreignKey.normalizedReferencedTable }

private fun TableStructure.requiredReferences() = foreignKeys
  .filter { nullableColumn(it) == null }
  .mapTo(
    destination = linkedSetOf(),
    transform = SchemaForeignKey::normalizedReferencedTable
  )

private fun TableStructure.nullableColumn(foreignKey: SchemaForeignKey): ColumnStructure? {
  val columnNames = foreignKey.columns.normalizedNames()
  return columns.firstOrNull { it.lookupName in columnNames && !it.notNull && !it.id && !it.rowId }
}

private fun List<TableStructure>.indexedKeys(): List<ReferencedKey> {
  val tablesByName = associateBy { it.name.normalizedSqlIdentifier() }
  return flatMap(TableStructure::foreignKeys)
    .mapNotNull { foreignKey ->
      tablesByName[foreignKey.normalizedReferencedTable]?.let { table ->
        ReferencedKey(
          table = table,
          columns = foreignKey.referencedColumns
        )
      }
    }
    .filterNot(ReferencedKey::isUniqueColumn)
    .distinct()
}

private class RowCopy(
  val change: TableChange,
  val sourceName: String,
  val conditions: List<String>,
  val checkedReferences: List<TableReference>,
  val selfReferences: SelfReferences?
)

private class SelfReferences(
  val references: List<TableReference>,
  val key: ColumnStructure,
  val columns: List<ColumnCopy>
)

private fun SelfReferences.mayMissRowsIn(table: TableStructure): Boolean {
  val tableName = table.name.normalizedSqlIdentifier()
  val previousReferences = table.foreignKeys
    .filter { it.normalizedReferencedTable == tableName }
    .map { it.columns.normalizedNames() to it.referencedColumns.normalizedNames() }
  return columns.any { column ->
    column.defaultsNull || listOf(column.previous.lookupName) to listOf(key.lookupName) !in previousReferences
  }
}

private fun List<String>.normalizedNames() = map(String::normalizedSqlIdentifier)

private data class ReferencedKey(
  val table: TableStructure,
  val columns: List<String>
) {
  val isUniqueColumn
    get() = columns.size == 1 && table.columns.any { column ->
      column.isUnique && column.lookupName == columns.single().normalizedSqlIdentifier()
    }
}
