package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.internal.Storage
import com.siimkinks.sqlitemagic.internal.nullableReadType
import com.siimkinks.sqlitemagic.internal.requiredReadType

internal fun <W, R, S : Any, E : SqlNullability> requiredDecodedType(
  storage: Storage<S>,
  encode: (W) -> S?,
  decode: (S) -> R,
  encodingNullness: E
): EncodingType<W, R, E, Required> {
  val readOrThrow = requiredReader(storage.read)
  val readOrNull = contextualRead(storage.read)
  return requiredReadType(
    storage = storage,
    encode = encode,
    read = { statement, index -> decode(storage.read(statement, index)) },
    requiredRead = { statement, index -> decode(readOrThrow(statement, index)) },
    nullableRead = { statement, index -> readOrNull(statement, index)?.let(decode) },
    encodingNullness = encodingNullness
  )
}

internal fun <W, R, S : Any, E : SqlNullability> nullableDecodedType(
  storage: Storage<S>,
  encode: (W) -> S?,
  decode: (S?) -> R,
  encodingNullness: E
): EncodingType<W, R, E, SqlNullable> {
  val readOrNull = contextualRead(storage.read)
  return nullableReadType(
    storage = storage,
    encode = encode,
    read = { statement, index -> decode(storage.read(statement, index)) },
    nullableRead = { statement, index -> decode(readOrNull(statement, index)) },
    encodingNullness = encodingNullness
  )
}
