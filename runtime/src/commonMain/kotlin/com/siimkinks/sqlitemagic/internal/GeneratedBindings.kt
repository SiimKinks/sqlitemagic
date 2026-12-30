package com.siimkinks.sqlitemagic.internal

import androidx.sqlite.SQLiteStatement

@InternalSqliteMagicApi
fun SQLiteStatement.bindIntegerOrNull(index: Int, value: Number?) = when (value) {
  null -> bindNull(index)
  else -> bindLong(index, value.toLong())
}

@InternalSqliteMagicApi
fun SQLiteStatement.bindRealOrNull(index: Int, value: Number?) = when (value) {
  null -> bindNull(index)
  else -> bindDouble(index, value.toDouble())
}

@InternalSqliteMagicApi
fun SQLiteStatement.bindBooleanOrNull(index: Int, value: Boolean?) = when (value) {
  null -> bindNull(index)
  else -> bindBoolean(index, value)
}

@InternalSqliteMagicApi
fun SQLiteStatement.bindTextOrNull(index: Int, value: String?) = when (value) {
  null -> bindNull(index)
  else -> bindText(index, value)
}

@InternalSqliteMagicApi
fun SQLiteStatement.bindBlobOrNull(index: Int, value: ByteArray?) = when (value) {
  null -> bindNull(index)
  else -> bindBlob(index, value)
}

@InternalSqliteMagicApi
fun MutableScatterMap<String, Any>.putNotNull(columnName: String, value: Any?) {
  if (value != null) {
    set(columnName, value)
  }
}

/** Generated code of a JVM module cannot name the exception, whose class differs on Android and on the desktop. */
@InternalSqliteMagicApi
fun throwSqlException(message: String): Nothing = throw SQLException(message)
