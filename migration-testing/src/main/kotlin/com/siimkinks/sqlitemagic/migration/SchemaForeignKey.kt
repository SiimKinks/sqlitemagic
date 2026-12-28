package com.siimkinks.sqlitemagic.migration

import com.siimkinks.sqlitemagic.migration.SchemaForeignKeyAction.NO_ACTION
import com.siimkinks.sqlitemagic.migration.testing.SchemaInspectionException
import com.siimkinks.sqlitemagic.migration.testing.SchemaSql
import com.siimkinks.sqlitemagic.migration.testing.SqlToken
import com.siimkinks.sqlitemagic.migration.testing.isPunctuation

enum class SchemaForeignKeyAction {
  NO_ACTION,
  RESTRICT,
  SET_NULL,
  SET_DEFAULT,
  CASCADE
}

data class SchemaForeignKey(
  val columns: List<String>,
  val referencedTable: String,
  val referencedColumns: List<String>,
  val onDelete: SchemaForeignKeyAction = NO_ACTION,
  val onUpdate: SchemaForeignKeyAction = NO_ACTION,
  val deferred: Boolean = false
) {
  companion object {
    private val deferredPattern = Regex("(?<!not )deferrable initially deferred")

    fun readAll(tableSql: String) = try {
      SchemaSql
        .columnClauses(tableSql)
        .flatMap(::foreignKeys)
    } catch (_: SchemaInspectionException) {
      emptyList()
    }

    private fun foreignKeys(clause: List<SqlToken>): List<SchemaForeignKey> {
      val foreignKey = clause.indexOfFirst { it.isKeyword("foreign") }
      val columns = when {
        foreignKey < 0 -> listOf(clause.first().text)
        else -> clause.identifiersIn(foreignKey + 2)
      }
      return clause.indices
        .filter { clause[it].isKeyword("references") }
        .map { index ->
          val constraints = clause
            .drop(index + 2)
            .takeWhile { !it.isKeyword("references") }
            .joinToString(separator = " ") { token ->
              when {
                token.quotedIdentifier || token.literal -> "?"
                else -> token.word
              }
            }
          SchemaForeignKey(
            columns = columns,
            referencedTable = clause[index + 1].text,
            referencedColumns = clause.identifiersIn(index + 2),
            onDelete = constraints.actionOn("delete"),
            onUpdate = constraints.actionOn("update"),
            deferred = deferredPattern.containsMatchIn(constraints)
          )
        }
    }

    private fun List<SqlToken>.identifiersIn(opening: Int) = drop(opening + 1)
      .takeWhile { !it.isPunctuation(")") }
      .filterNot { it.isPunctuation(",") }
      .map(SqlToken::text)

    private fun String.actionOn(event: String) = SchemaForeignKeyAction.entries.firstOrNull { action ->
      "on $event ${action.name.lowercase().replace(oldChar = '_', newChar = ' ')}" in this
    } ?: NO_ACTION

    private fun SqlToken.isKeyword(keyword: String) = !quotedIdentifier && !literal && word == keyword
  }
}
