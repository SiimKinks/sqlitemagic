package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.internal.getBlobOrNull
import com.siimkinks.sqlitemagic.internal.getTextOrNull

internal class RowMatcher(private val ignoresNulls: Boolean) : BoundValues() {
  private lateinit var row: SQLiteStatement
  var matches = true
    private set

  fun compareWith(row: SQLiteStatement) {
    this.row = row
    matches = true
  }

  override fun bindBlob(index: Int, value: ByteArray) {
    matches = matches && value.contentEquals(row.getBlobOrNull(index - 1))
  }

  override fun bindDouble(index: Int, value: Double) {
    matches = matches && when {
      value.isNaN() -> ignoresNulls || row.isNull(index - 1)
      else -> row.getDouble(index - 1) == value && (value != 0.0 || !row.isNull(index - 1))
    }
  }

  override fun bindLong(index: Int, value: Long) {
    matches = matches && row.getLong(index - 1) == value && (value != 0L || !row.isNull(index - 1))
  }

  override fun bindText(index: Int, value: String) {
    matches = matches && row.getTextOrNull(index - 1) == value
  }

  override fun bindNull(index: Int) {
    matches = matches && (ignoresNulls || row.isNull(index - 1))
  }
}

internal class RecordedRow(columnCount: Int) : BoundValues() {
  private val values = arrayOfNulls<Any>(columnCount)

  override fun bindBlob(index: Int, value: ByteArray) {
    values[index - 1] = value
  }

  override fun bindDouble(index: Int, value: Double) {
    values[index - 1] = value
  }

  override fun bindLong(index: Int, value: Long) {
    values[index - 1] = value
  }

  override fun bindText(index: Int, value: String) {
    values[index - 1] = value
  }

  override fun bindNull(index: Int) {
    values[index - 1] = null
  }

  override fun getBlob(index: Int) = values[index] as ByteArray

  override fun getDouble(index: Int) = values[index] as? Double ?: 0.0

  override fun getLong(index: Int) = values[index] as? Long ?: 0L

  override fun getText(index: Int) = values[index] as String

  override fun isNull(index: Int) = when (val value = values[index]) {
    is Double -> value.isNaN()
    else -> value == null
  }
}

internal abstract class BoundValues : SQLiteStatement {
  override fun getBlob(index: Int): ByteArray = notExecutable()

  override fun getDouble(index: Int): Double = notExecutable()

  override fun getLong(index: Int): Long = notExecutable()

  override fun getText(index: Int): String = notExecutable()

  override fun isNull(index: Int): Boolean = notExecutable()

  override fun getColumnCount(): Int = notExecutable()

  override fun getColumnName(index: Int): String = notExecutable()

  override fun getColumnType(index: Int): Int = notExecutable()

  override fun step(): Boolean = notExecutable()

  override fun reset() = notExecutable()

  override fun clearBindings() = notExecutable()

  override fun close() = Unit

  private fun notExecutable(): Nothing = error("Only receives values")
}
