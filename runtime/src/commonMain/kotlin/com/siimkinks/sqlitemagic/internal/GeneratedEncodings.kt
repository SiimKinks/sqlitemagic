package com.siimkinks.sqlitemagic.internal

import com.siimkinks.sqlitemagic.EncodingType
import com.siimkinks.sqlitemagic.NullAwareRead
import com.siimkinks.sqlitemagic.Required
import com.siimkinks.sqlitemagic.SqlNullability
import com.siimkinks.sqlitemagic.SqlNullable
import com.siimkinks.sqlitemagic.internal.sql.NativeValue
import kotlin.jvm.JvmName

@InternalSqliteMagicApi
class ParameterEncoding<in W, out R, out N : SqlNullability, out T> internal constructor(
  internal val encode: (W) -> NativeValue,
  internal val nonNullRead: ValueRead<R>,
  internal val selectRead: ValueRead<T>,
  internal val nullness: N
)

@InternalSqliteMagicApi
@JvmName("requiredEncodingParameterEncoding")
fun <W, R, RN : SqlNullability> EncodingType<W, R, Required, RN>.parameterEncoding() = requiredEncoding()

@InternalSqliteMagicApi
@JvmName("nullableEncodingParameterEncoding")
fun <W, R, RN : SqlNullability> EncodingType<W, R, SqlNullable, RN>.parameterEncoding() = nullableEncoding()

@InternalSqliteMagicApi
fun <H : Any, R, E : SqlNullability, RN : SqlNullability> EncodingType<H, R, E, RN>.nullBypassParameterEncoding() =
  nullBypassEncoding()

@InternalSqliteMagicApi
@Suppress("UNUSED_PARAMETER")
fun <W, R, S : Any, E : SqlNullability> requiredReadType(
  storage: Storage<S>,
  encode: (W) -> S?,
  read: ValueRead<R>,
  requiredRead: ValueRead<R>,
  nullableRead: ValueRead<R?>,
  encodingNullness: E
): EncodingType<W, R, E, Required> {
  val nonNullRead = NullAwareRead(
    read = read,
    orThrow = requiredRead,
    orNull = nullableRead
  )
  return EncodingType(
    encode = storage.encoding(encode),
    nonNullRead = nonNullRead,
    selectRead = nonNullRead.orThrow,
    readNullness = Required
  )
}

@InternalSqliteMagicApi
@Suppress("UNUSED_PARAMETER")
fun <W, R, S : Any, E : SqlNullability> nullableReadType(
  storage: Storage<S>,
  encode: (W) -> S?,
  read: ValueRead<R>,
  nullableRead: ValueRead<R>,
  encodingNullness: E
): EncodingType<W, R, E, SqlNullable> = EncodingType(
  encode = storage.encoding(encode),
  nonNullRead = read,
  selectRead = nullableRead,
  readNullness = SqlNullable
)

private fun <W, S : Any> Storage<S>.encoding(toStorage: (W) -> S?): (W) -> NativeValue = {
  toStorage(it)?.let(encode) ?: NativeValue.Null
}
