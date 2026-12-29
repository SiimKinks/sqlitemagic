package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.internal.ParameterEncoding
import com.siimkinks.sqlitemagic.internal.SQLException
import com.siimkinks.sqlitemagic.internal.ValueRead
import com.siimkinks.sqlitemagic.internal.sql.NativeValue

/**
 * Nullability of SQL values -- either [Required] or [SqlNullable].
 */
sealed interface SqlNullability

/**
 * SQL values that are never NULL.
 */
data object Required : SqlNullability

/**
 * SQL values that can be NULL.
 */
data object SqlNullable : SqlNullability

/**
 * Type of selected values: a type such as `SqlType.LONG`, or a column whose values are read the same way.
 *
 * @param R Kotlin type of the values
 * @param N Nullability -- either [Required] or [SqlNullable]
 * @param T Return type (when the value is selected)
 */
sealed interface ReadContract<out R, out N : SqlNullability, out T>

@Suppress("UNCHECKED_CAST")
internal val <T> ReadContract<*, *, T>.columnRead
  get() = when (this) {
    is ReadType -> selectRead
    is Column<*, *, *, *, *, *, *> -> when (nullness) {
      Required -> requiredReader(selectRead)
      SqlNullable -> selectRead
    } as ValueRead<T>
  }.direct

@Suppress("UNCHECKED_CAST")
internal fun <T> ReadContract<*, *, T>.readValue(statement: SQLiteStatement, index: Int) = when (this) {
  is ReadType -> selectRead(statement, index)
  is Column<*, *, *, *, *, *, *> -> {
    val read = selectRead
    when {
      nullness == SqlNullable -> read(statement, index)
      read is NullAwareRead -> read.orThrow(statement, index)
      statement.isNull(index) -> throw requiredSqlNull()
      else -> read(statement, index)
    } as T
  }
}

/**
 * Type of SQL values, which defines how they are read.
 *
 * @param R Kotlin type of the values
 * @param N Nullability -- either [Required] or [SqlNullable]
 * @param T Return type (when the value is selected)
 */
open class ReadType<out R, out N : SqlNullability, out T> internal constructor(
  internal val nonNullRead: ValueRead<R>,
  internal val selectRead: ValueRead<T>,
  internal val readNullness: N
) : ReadContract<R, N, T> {
  /** A racing first use may build an equal immutable copy; final fields make either safe to publish. */
  private var nullableForm: ReadType<R, SqlNullable, R?>? = null

  /**
   * Nullable version of this type, which reads SQL NULL values as `null`.
   */
  open val nullable: ReadType<R, SqlNullable, R?>
    get() = nullableForm ?: ReadType(
      nonNullRead = nonNullRead,
      selectRead = nullableRead(),
      readNullness = SqlNullable
    ).also { nullableForm = it }

  internal fun nullableRead() = contextualRead(nonNullRead)
}

/**
 * Type of SQL values, which defines how they are read and how Kotlin values are converted to SQL.
 *
 * @param W Kotlin type of the values converted to SQL
 * @param R Kotlin type of the read values
 * @param N Nullability -- either [Required] or [SqlNullable]
 * @param T Return type (when the value is selected)
 */
open class EncodableReadType<W, out R, out N : SqlNullability, out T> internal constructor(
  internal val encode: (W) -> NativeValue,
  nonNullRead: ValueRead<R>,
  selectRead: ValueRead<T>,
  readNullness: N
) : ReadType<R, N, T>(
  nonNullRead = nonNullRead,
  selectRead = selectRead,
  readNullness = readNullness
) {
  private var encodableNullableForm: EncodableReadType<W, R, SqlNullable, R?>? = null

  /**
   * Nullable version of this type, which reads SQL NULL values as `null`.
   */
  override val nullable: EncodableReadType<W, R, SqlNullable, R?>
    get() = encodableNullableForm ?: EncodableReadType(
      encode = encode,
      nonNullRead = nonNullRead,
      selectRead = nullableRead(),
      readNullness = SqlNullable
    ).also { encodableNullableForm = it }
}

/**
 * Type of SQL values that can be bound as query arguments, for example [SqlType.STRING] or a generated transformer
 * type.
 *
 * @param W Kotlin type of the values converted to SQL
 * @param R Kotlin type of the read values
 * @param E Nullability of the converted values -- either [Required] or [SqlNullable]
 * @param N Nullability of the read values -- either [Required] or [SqlNullable]
 */
class EncodingType<W, out R, out E : SqlNullability, out N : SqlNullability> internal constructor(
  encode: (W) -> NativeValue,
  nonNullRead: ValueRead<R>,
  selectRead: ValueRead<R>,
  readNullness: N
) : EncodableReadType<W, R, N, R>(
  encode = encode,
  nonNullRead = nonNullRead,
  selectRead = selectRead,
  readNullness = readNullness
) {
  private var requiredEncodingCache: ParameterEncoding<W, R, Required, R>? = null
  private var nullableEncodingCache: ParameterEncoding<W, R, SqlNullable, R?>? = null
  private var nullBypassEncodingCache: ParameterEncoding<W?, R, SqlNullable, R?>? = null

  internal fun requiredEncoding() = requiredEncodingCache ?: ParameterEncoding(
    encode = encode,
    nonNullRead = nonNullRead,
    selectRead = selectRead,
    nullness = Required
  ).also { requiredEncodingCache = it }

  internal fun nullableEncoding() = nullableEncodingCache ?: ParameterEncoding(
    encode = encode,
    nonNullRead = nonNullRead,
    selectRead = nullableRead(),
    nullness = SqlNullable
  ).also { nullableEncodingCache = it }

  internal fun nullBypassEncoding() = nullBypassEncodingCache ?: ParameterEncoding(
    encode = { value: W? -> value?.let(encode) ?: NativeValue.Null },
    nonNullRead = nonNullRead,
    selectRead = nullableRead(),
    nullness = SqlNullable
  ).also { nullBypassEncodingCache = it }
}

internal const val REQUIRED_SQL_NULL = "Required SQL result returned SQL NULL"

internal fun requiredSqlNull() = SQLException(REQUIRED_SQL_NULL)

internal fun <T> requiredReader(read: ValueRead<T>): ValueRead<T> = when (read) {
  is NullAwareRead<T> -> read.orThrow
  is RequiredRead<T> -> read
  else -> RequiredRead(
    read = read,
    checkedRead = { statement, index ->
      when {
        statement.isNull(index) -> throw requiredSqlNull()
        else -> read(statement, index)
      }
    }
  )
}

internal fun <R> contextualRead(read: ValueRead<R>): ValueRead<R?> = when (read) {
  is NullAwareRead<R> -> read.orNull
  is RequiredRead<R> -> contextualRead(read.read)
  is NullableRead<*>,
  is NullSafeRead<*> -> read
  else -> NullableRead(read)
}

internal val <T> ValueRead<T>.direct
  get() = when (this) {
    is NullAwareRead<T> -> read
    is RequiredRead<T> -> checkedRead
    is NullSafeRead<T> -> read
    else -> this
  }

internal class NullAwareRead<T>(
  val read: ValueRead<T>,
  orThrow: ValueRead<T>,
  orNull: ValueRead<T?>
) : ValueRead<T> by read {
  val orThrow: ValueRead<T> = RequiredRead(
    read = this,
    checkedRead = orThrow
  )
  val orNull: ValueRead<T?> = NullSafeRead(orNull)
}

private class NullSafeRead<T>(val read: ValueRead<T>) : ValueRead<T> by read

private class RequiredRead<T>(
  val read: ValueRead<T>,
  val checkedRead: ValueRead<T>
) : ValueRead<T> by checkedRead

private class NullableRead<T>(private val read: ValueRead<T>) : ValueRead<T?> {
  override fun invoke(statement: SQLiteStatement, index: Int) = when {
    statement.isNull(index) -> null
    else -> read(statement, index)
  }
}
