package com.siimkinks.sqlitemagic.foreignkey

import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.siimkinks.sqlitemagic.Environment
import com.siimkinks.sqlitemagic.annotation.TableOption.TEMPORARY
import com.siimkinks.sqlitemagic.element.TypeKey
import com.siimkinks.sqlitemagic.manager.normalizedSqlIdentifier
import com.siimkinks.sqlitemagic.model.ColumnElement
import com.siimkinks.sqlitemagic.model.ColumnSeed
import com.siimkinks.sqlitemagic.model.ModelCollectionReporter
import com.siimkinks.sqlitemagic.model.TableElement
import com.siimkinks.sqlitemagic.model.TableSeed
import com.siimkinks.sqlitemagic.utils.displayName
import com.siimkinks.sqlitemagic.utils.typeKey
import com.squareup.kotlinpoet.ksp.toClassName

internal class ForeignKeyResolver(
  private val environment: Environment,
  private val tableSeeds: Map<TypeKey, TableSeed>,
  private val reporter: ModelCollectionReporter
) {
  fun resolve(tableSeed: TableSeed, column: ColumnSeed) = column.foreignKeys.mapNotNull { seed ->
    val symbol = column.roundElement.sourceDeclaration
    fun reportColumn(message: String) = report(
      message = "$message: ${column.diagnosticPath}",
      symbol = symbol
    )

    val definesReference = seed.references != null || seed.referencedColumns.isNotEmpty()
    when {
      seed.columns.isNotEmpty() -> reportColumn("@ForeignKey columns are only valid on a @Table class")
      column.relationshipTypeKey != null && definesReference -> reportColumn(
        "@ForeignKey of a relationship always references its @Id; remove references and referencedColumns"
      )
      seed.referencedColumns.size > 1 -> reportColumn(
        "@ForeignKey of a property references one column; declare a foreign key of several columns on the @Table class"
      )
      else -> resolve(
        seed = seed,
        tableSeed = tableSeed,
        referencedTypeKey = column.relationshipTypeKey ?: seed.references?.typeKey(),
        columnNames = listOf(column.columnName),
        diagnosticPath = column.diagnosticPath,
        symbol = symbol
      )
    }
  }

  fun resolve(tableSeed: TableSeed, columns: List<ColumnElement>): List<ForeignKeyElement> {
    val modelName = tableSeed.classDeclaration.displayName()
    val columnNames = columns.map(ColumnElement::columnName)
    return tableSeed.foreignKeys.mapNotNull { seed ->
      when {
        seed.columns.size < 2 -> report(
          message = "@ForeignKey of a @Table class needs at least two columns; declare a foreign key of one column " +
              "on its property: $modelName",
          symbol = tableSeed.classDeclaration
        )
        seed.columns.size != seed.referencedColumns.size -> report(
          message = "@ForeignKey needs as many referencedColumns as columns: $modelName",
          symbol = tableSeed.classDeclaration
        )
        else -> columnNames
          .resolveAll(
            names = seed.columns,
            tableName = modelName,
            diagnosticPath = modelName,
            symbol = tableSeed.classDeclaration
          )
          ?.let { resolvedColumnNames ->
            resolve(
              seed = seed,
              tableSeed = tableSeed,
              referencedTypeKey = seed.references?.typeKey(),
              columnNames = resolvedColumnNames,
              diagnosticPath = modelName,
              symbol = tableSeed.classDeclaration
            )
          }
      }
    }
  }

  private fun resolve(
    seed: ForeignKeySeed,
    tableSeed: TableSeed,
    referencedTypeKey: TypeKey?,
    columnNames: List<String>,
    diagnosticPath: String,
    symbol: KSAnnotated
  ): ForeignKeyElement? {
    if (referencedTypeKey == null) {
      return report(
        message = "@ForeignKey needs the referenced table, such as @ForeignKey(Author::class): $diagnosticPath",
        symbol = symbol
      )
    }
    val referenced = tableSeeds[referencedTypeKey]?.let(::ReferencedTable)
      ?: environment.tableElements[referencedTypeKey]?.let(::ReferencedTable)
      ?: return report(
        message = "@ForeignKey must reference a @Table of the same module: $diagnosticPath; $referencedTypeKey",
        symbol = symbol
      )
    if (referenced.isTemporary != (TEMPORARY in tableSeed.options)) {
      return report(
        message = "@ForeignKey cannot connect a temporary and a persistent table: $diagnosticPath; " +
            referenced.modelName,
        symbol = symbol
      )
    }
    val referencedColumnNames = when {
      seed.referencedColumns.isNotEmpty() -> referenced.columnNames.resolveAll(
        names = seed.referencedColumns,
        tableName = referenced.modelName,
        diagnosticPath = diagnosticPath,
        symbol = symbol
      ) ?: return null
      referenced.idColumnName != null -> listOf(referenced.idColumnName)
      else -> return report(
        message = "@ForeignKey needs referencedColumns, because the referenced table has no @Id: $diagnosticPath; " +
            referenced.modelName,
        symbol = symbol
      )
    }
    return ForeignKeyElement(
      columnNames = columnNames,
      referencedTableTypeKey = referencedTypeKey,
      referencedTableName = referenced.tableName,
      referencedColumnNames = referencedColumnNames,
      onDelete = seed.onDelete,
      onUpdate = seed.onUpdate,
      isDeferred = seed.isDeferred
    )
  }

  private fun List<String>.resolveAll(
    names: List<String>,
    tableName: String,
    diagnosticPath: String,
    symbol: KSAnnotated
  ): List<String>? {
    val namesByNormalizedName = associateBy(String::normalizedSqlIdentifier)
    val (known, unknown) = names.partition { it.normalizedSqlIdentifier() in namesByNormalizedName }
    if (unknown.isNotEmpty()) {
      return report(
        message = "@ForeignKey refers to ${unknown.joinToString { "'$it'" }}, which is not a column of $tableName: " +
            diagnosticPath,
        symbol = symbol
      )
    }
    return known.map { namesByNormalizedName.getValue(it.normalizedSqlIdentifier()) }
  }

  private fun report(message: String, symbol: KSAnnotated): Nothing? {
    reporter.error(
      message = message,
      symbol = symbol
    )
    return null
  }
}

private class ReferencedTable(
  val modelName: String,
  val tableName: String,
  val isTemporary: Boolean,
  val idColumnName: String?,
  val columnNames: List<String>
) {
  constructor(seed: TableSeed) : this(
    modelName = seed.classDeclaration.displayName(),
    tableName = seed.tableName,
    isTemporary = TEMPORARY in seed.options,
    idColumnName = seed.idSeed?.columnName,
    columnNames = seed.columnSeeds.map(ColumnSeed::columnName)
  )

  constructor(table: TableElement) : this(
    modelName = table.modelName,
    tableName = table.tableName,
    isTemporary = TEMPORARY in table.options,
    idColumnName = table.idColumn?.columnName,
    columnNames = table.allColumns.map(ColumnElement::columnName)
  )
}

internal fun KSClassDeclaration.typeKey() = toClassName().typeKey()
