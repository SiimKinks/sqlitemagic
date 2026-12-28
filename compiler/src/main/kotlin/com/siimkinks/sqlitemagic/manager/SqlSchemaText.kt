package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.SqlAffinity.INTEGER
import com.siimkinks.sqlitemagic.internal.SqliteIdentifier
import com.siimkinks.sqlitemagic.migration.SchemaForeignKey
import com.siimkinks.sqlitemagic.migration.SchemaSqlComparison

private val unsupportedAppendConstraintPattern = Regex("""(?i)\b(PRIMARY\s+KEY|UNIQUE)\b""")
private val uniquePattern = Regex("""(?i)\bUNIQUE\b""")
private val referencesPattern = Regex("""(?i)\bREFERENCES\b""")
private val nonConstantDefaultPattern = Regex(
  """(?i)\bDEFAULT\s+(?:CURRENT_TIME|CURRENT_DATE|CURRENT_TIMESTAMP|\()"""
)
private val nonNullDefaultPattern = Regex("""(?i)(?<!\bSET )\bDEFAULT\b(?!\s+NULL\b)""")
private val withoutRowIdPattern = Regex("""(?i)\bWITHOUT\s+ROWID\b""")
private const val normalizedTableName = "__TABLE__"

internal val ROW_ID_PSEUDO_COLUMNS = listOf("rowid", "oid", "_rowid_")

internal fun normalizeSql(
  schema: String,
  ownTableName: String?,
  renames: Map<String, String>
) = SchemaSqlComparison.key(
  sql = schema,
  identifiers = buildMap {
    putAll(renames.filterKeys(String::isNotEmpty))
    ownTableName
      ?.takeIf(String::isNotEmpty)
      ?.let { put(it, normalizedTableName) }
  }
)

internal fun DatabaseStructure.sameSchemaAs(other: DatabaseStructure) =
  tables.sameSchemaAs(other = other.tables, same = TableStructure::sameSchemaAs) &&
      indices.sameSchemaAs(other = other.indices, same = IndexStructure::sameSchemaAs) &&
      temporaryTables.sameSchemaAs(other = other.temporaryTables, same = TableStructure::sameSchemaAs) &&
      temporaryIndices.sameSchemaAs(other = other.temporaryIndices, same = IndexStructure::sameSchemaAs) &&
      views == other.views &&
      temporaryViews == other.temporaryViews &&
      fullTextIndices.sameSchemaAs(other = other.fullTextIndices, same = FullTextIndexStructure::sameSchemaAs)

internal fun TableStructure.sameSchemaAs(other: TableStructure) = name == other.name &&
    columns.size == other.columns.size &&
    (columns zip other.columns).all { (column, otherColumn) -> column.sameSchemaAs(otherColumn) } &&
    schema.sameSqlAs(other.schema)

internal fun ColumnStructure.sameSchemaAs(other: ColumnStructure) = copy(
  schema = other.schema,
  transformedImplicitDefault = other.transformedImplicitDefault
) == other &&
    schema.sameSqlAs(other.schema)

internal fun IndexStructure.sameSchemaAs(other: IndexStructure) = copy(indexSql = other.indexSql) == other &&
    indexSql.sameSqlAs(other.indexSql)

internal fun FullTextIndexStructure.sameSchemaAs(other: FullTextIndexStructure) = copy(
  tableSql = other.tableSql,
  triggers = other.triggers
) == other &&
    tableSql.sameSqlAs(other.tableSql) &&
    triggers.sameSchemaAs(other = other.triggers, same = String::sameSqlAs)

private fun <T> Map<String, T>.sameSchemaAs(
  other: Map<String, T>,
  same: (T, T) -> Boolean
) = keys == other.keys && all { (name, value) -> same(value, other.getValue(name)) }

private fun String.sameSqlAs(other: String) = this == other ||
    SchemaSqlComparison.key(this) == SchemaSqlComparison.key(other)

internal fun String.withoutTableColumns(): String {
  var index = 0
  while (index < length) {
    when (val closing = this[index].sqlClosingQuote()) {
      null -> when (this[index]) {
        '(' -> {
          val columnsStart = index
          var depth = 1
          index++
          while (index < length && depth > 0) {
            when (val nestedClosing = this[index].sqlClosingQuote()) {
              null -> when (this[index]) {
                '(' -> {
                  depth++
                  index++
                }
                ')' -> {
                  depth--
                  index++
                }
                else -> index++
              }
              else -> index = quotedSqlSegmentEnd(
                startIndex = index,
                closing = nestedClosing
              ) ?: length
            }
          }
          return when (depth) {
            0 -> "${substring(startIndex = 0, endIndex = columnsStart)}(__COLUMNS__)${substring(startIndex = index)}"
            else -> this
          }
        }
        else -> index++
      }
      else -> index = quotedSqlSegmentEnd(
        startIndex = index,
        closing = closing
      ) ?: length
    }
  }
  return this
}

internal fun ColumnStructure.requiresValueDuringRebuild(table: TableStructure) = requiresValue ||
    (id && table.isWithoutRowId)

internal fun ColumnStructure.isNotNullIn(table: TableStructure) = notNull ||
    (id && (sqlType == INTEGER.name || table.isWithoutRowId))

internal val ColumnStructure.hasDefault
  get() = nonNullDefaultPattern.containsMatchIn(schema.withoutQuotedSqlSegments())

internal val TableStructure.isWithoutRowId
  get() = withoutRowIdPattern.containsMatchIn(schema.withoutQuotedSqlSegments())

internal val ColumnStructure.isUnique
  get() = id || rowId || uniquePattern.containsMatchIn(schema.withoutQuotedSqlSegments())

internal fun ColumnStructure.canBeAddedWithAlterTable(): Boolean {
  if (id || autoIncrement || requiresValue) return false
  val schemaWithoutQuotedSegments = schema.withoutQuotedSqlSegments()
  if (unsupportedAppendConstraintPattern.containsMatchIn(schemaWithoutQuotedSegments)) return false
  if (nonConstantDefaultPattern.containsMatchIn(schemaWithoutQuotedSegments)) return false
  return !hasDefault || !referencesPattern.containsMatchIn(schemaWithoutQuotedSegments)
}

internal fun TableStructure.normalizedReferencedTableNames() = foreignKeys.mapTo(
  destination = linkedSetOf(),
  transform = SchemaForeignKey::normalizedReferencedTable
)

internal val SchemaForeignKey.normalizedReferencedTable get() = referencedTable.normalizedSqlIdentifier()

internal val ColumnStructure.lookupName get() = name.normalizedSqlIdentifier()

internal fun String.normalizedSqlIdentifier() = SqliteIdentifier(this).normalizedName

private fun String.withoutQuotedSqlSegments(): String {
  val result = StringBuilder(length)
  var index = 0
  while (index < length) {
    val closing = this[index].sqlClosingQuote()
    if (closing == null) {
      result.append(this[index])
      index++
      continue
    }
    val segmentEnd = quotedSqlSegmentEnd(
      startIndex = index,
      closing = closing
    ) ?: length
    while (index < segmentEnd) {
      result.append(' ')
      index++
    }
  }
  return result.toString()
}

private fun String.quotedSqlSegmentEnd(
  startIndex: Int,
  closing: Char
): Int? {
  var index = startIndex + 1
  while (index < length) {
    when (closing) {
      this[index] -> when {
        closing != ']' && index + 1 < length && this[index + 1] == closing -> index += 2
        else -> return index + 1
      }
      else -> index++
    }
  }
  return null
}

private fun Char.sqlClosingQuote() = when (this) {
  '\'', '"', '`' -> this
  '[' -> ']'
  else -> null
}
