package com.siimkinks.sqlitemagic.internal

import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.NullAwareRead
import com.siimkinks.sqlitemagic.internal.sql.NativeValue

@InternalSqliteMagicApi
class Storage<S : Any> internal constructor(
  internal val encode: (S) -> NativeValue,
  read: ValueRead<S>,
  requiredRead: ValueRead<S>,
  nullableRead: ValueRead<S?>
) {
  internal val read: ValueRead<S> = NullAwareRead(
    read = read,
    orThrow = requiredRead,
    orNull = nullableRead
  )
}

@InternalSqliteMagicApi
object SqlStorage {
  val LONG = Storage(
    encode = NativeValue::Integer,
    read = SQLiteStatement::getLong,
    requiredRead = SQLiteStatement::getRequiredLong,
    nullableRead = nullableRead(SQLiteStatement::getLong)
  )
  val INT = Storage(
    encode = { NativeValue.Integer(it.toLong()) },
    read = SQLiteStatement::getInt,
    requiredRead = { statement, index -> statement.getRequiredLong(index).toInt() },
    nullableRead = nullableRead(SQLiteStatement::getInt)
  )
  val SHORT = Storage(
    encode = { NativeValue.Integer(it.toLong()) },
    read = { statement, index -> statement.getLong(index).toShort() },
    requiredRead = { statement, index -> statement.getRequiredLong(index).toShort() },
    nullableRead = nullableRead { statement, index -> statement.getLong(index).toShort() }
  )
  val DOUBLE = Storage(
    encode = ::encodeReal,
    read = SQLiteStatement::getDouble,
    requiredRead = SQLiteStatement::getRequiredDouble,
    nullableRead = nullableRead(SQLiteStatement::getDouble)
  )
  val FLOAT = Storage(
    encode = { encodeReal(it.toDouble()) },
    read = SQLiteStatement::getFloat,
    requiredRead = { statement, index -> statement.getRequiredDouble(index).toFloat() },
    nullableRead = nullableRead(SQLiteStatement::getFloat)
  )
  val STRING = Storage(
    encode = NativeValue::Text,
    read = SQLiteStatement::getText,
    requiredRead = SQLiteStatement::getRequiredText,
    nullableRead = SQLiteStatement::getTextOrNull
  )
  val BOOLEAN = Storage(
    encode = ::encodeBoolean,
    read = SQLiteStatement::getBoolean,
    requiredRead = { statement, index -> statement.getRequiredLong(index) != 0L },
    nullableRead = nullableRead(SQLiteStatement::getBoolean)
  )
  val BYTE = Storage(
    encode = { NativeValue.Blob.owned(byteArrayOf(it)) },
    read = { statement, index -> statement.getBlob(index).first() },
    requiredRead = { statement, index -> statement.getRequiredBlob(index).first() },
    nullableRead = { statement, index -> statement.getBlobOrNull(index)?.first() }
  )
  val BYTE_ARRAY = Storage(
    encode = NativeValue.Blob::copyOf,
    read = SQLiteStatement::getBlob,
    requiredRead = SQLiteStatement::getRequiredBlob,
    nullableRead = SQLiteStatement::getBlobOrNull
  )
  val BOXED_BYTE_ARRAY = Storage(
    encode = { NativeValue.Blob.owned(it.toByteArray()) },
    read = { statement, index -> statement.getBlob(index).toTypedArray() },
    requiredRead = { statement, index -> statement.getRequiredBlob(index).toTypedArray() },
    nullableRead = { statement, index -> statement.getBlobOrNull(index)?.toTypedArray() }
  )
}

private inline fun <S : Any> nullableRead(
  crossinline read: (SQLiteStatement, Int) -> S
) = ValueRead { statement, index ->
  when {
    statement.isNull(index) -> null
    else -> read(statement, index)
  }
}

private fun encodeReal(value: Double): NativeValue.Real {
  require(!value.isNaN()) { "NaN cannot be encoded as a required SQL REAL value" }
  return NativeValue.Real(value)
}

private fun encodeBoolean(value: Boolean) = NativeValue.Integer(
  when {
    value -> 1L
    else -> 0L
  }
)
