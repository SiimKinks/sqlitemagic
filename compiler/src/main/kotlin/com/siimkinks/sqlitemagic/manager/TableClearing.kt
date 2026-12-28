package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.internal.SqliteSchema
import com.siimkinks.sqlitemagic.migration.SchemaForeignKey
import com.siimkinks.sqlitemagic.migration.SchemaForeignKeyAction.RESTRICT
import com.siimkinks.sqlitemagic.model.TableElement
import com.siimkinks.sqlitemagic.utils.qualifiedSqlIdentifier

internal class TableClearing(
  val schema: SqliteSchema,
  val referenceClearings: List<String>,
  val tableNames: List<String>
)

internal fun List<TableElement>.clearings() = groupBy(TableElement::schema).flatMap { (schema, tables) ->
  tables
    .map(TableStructure::from)
    .asReversed()
    .groupedReferencesFirst(
      name = TableStructure::name,
      references = TableStructure::normalizedReferencedTableNames
    )
    .asReversed()
    .map { group ->
      TableClearing(
        schema = schema,
        referenceClearings = group
          .mutualReferences()
          .filter { (_, foreignKey) -> group.size > 1 || foreignKey.blocksClearingOwnTable }
          .clearingSql(schema::qualifiedSqlIdentifier),
        tableNames = group
          .groupedReferencesFirst(
            name = TableStructure::name,
            references = { it.requiredReferences(SchemaForeignKey::isCheckedImmediately) }
          )
          .flatten()
          .map(TableStructure::name)
          .asReversed()
      )
    }
}

private val SchemaForeignKey.isCheckedImmediately get() = !deferred || onDelete == RESTRICT
