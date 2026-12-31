package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_VALUES
import com.siimkinks.sqlitemagic.internal.EntityIdentityAdapter
import com.siimkinks.sqlitemagic.internal.MutableScatterMap
import com.siimkinks.sqlitemagic.internal.SqlUtil.quoteSqlIdentifier

internal class EntitySql {
  private val insertSql = arrayOfNulls<String>(CONFLICT_VALUES.size)
  private val defaultUpdateSql = arrayOfNulls<String>(CONFLICT_VALUES.size)
  private val updateSql = MutableScatterMap<String, Array<String?>>(initialCapacity = 0)
  private val deleteOneSql = MutableScatterMap<String, String>(initialCapacity = 0)
  private val storedRowSql = MutableScatterMap<String, StoredRowSql>(initialCapacity = 0)
  private var deleteTableSql: String? = null

  fun insert(template: String, conflictAlgorithm: Int) = insertSql.formatted(
    template = template,
    conflictAlgorithm = conflictAlgorithm
  )

  fun defaultUpdate(template: String, conflictAlgorithm: Int) = defaultUpdateSql.formatted(
    template = template,
    conflictAlgorithm = conflictAlgorithm
  )

  fun update(template: String, conflictAlgorithm: Int) =
    (updateSql[template] ?: arrayOfNulls<String>(CONFLICT_VALUES.size).also { updateSql[template] = it })
      .formatted(
        template = template,
        conflictAlgorithm = conflictAlgorithm
      )

  fun deleteOne(tableSource: String, columnName: String) = deleteOneSql[columnName]
    ?: "DELETE FROM $tableSource WHERE ${quoteSqlIdentifier(columnName)} IN (?)"
        .also { deleteOneSql[columnName] = it }

  fun deleteTable(tableSource: String) = deleteTableSql
    ?: "DELETE FROM $tableSource WHERE 1".also { deleteTableSql = it }

  fun storedRows(adapter: EntityIdentityAdapter<*>, columnName: String) = storedRowSql[columnName]
    ?: StoredRowSql(
      adapter = adapter,
      columnName = columnName
    )
      .also { storedRowSql[columnName] = it }

  private fun Array<String?>.formatted(template: String, conflictAlgorithm: Int) = this[conflictAlgorithm]
    ?: template
      .replaceFirst(
        oldValue = "%s",
        newValue = CONFLICT_VALUES[conflictAlgorithm]
      )
      .also { this[conflictAlgorithm] = it }
}
