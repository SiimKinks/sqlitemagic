package com.siimkinks.sqlitemagic.model

import com.siimkinks.sqlitemagic.SqlStorageType
import com.siimkinks.sqlitemagic.WriterTypes.nullnessType
import com.siimkinks.sqlitemagic.transformer.TransformerElement
import com.siimkinks.sqlitemagic.writer.databaseValueGetter
import com.siimkinks.sqlitemagic.writer.decodedOrNull
import com.siimkinks.sqlitemagic.writer.nullableDatabaseValueGetter
import com.siimkinks.sqlitemagic.writer.requiredDatabaseValueGetter
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.TypeName

internal class ScalarFieldRead(
  deserializedType: TypeName,
  private val sqlStorageType: SqlStorageType,
  private val transformer: TransformerElement?,
  isSqlNullable: Boolean,
  private val checksRequiredNull: Boolean,
  private val columnName: String,
  private val propertyName: String
) {
  private val hostType = deserializedType.copy(nullable = false)
  private val readerNullable = transformer?.decoderResultNullable == true
  val descriptorResultType = hostType.copy(nullable = readerNullable)
  val selectedType = hostType.copy(
    nullable = when {
      !isSqlNullable -> false
      transformer?.decoderInputNullable == true -> readerNullable
      else -> true
    }
  )
  val descriptorName = when {
    transformer != null -> transformer.sqlTypeSelectorName
    else -> sqlStorageType.name
  }
  val nullness = nullnessType(nullable = isSqlNullable)
  val selectedRead = when {
    isSqlNullable -> nullableReadCode(
      sqlStorageType = sqlStorageType,
      transformer = transformer
    )
    else -> requiredReadCode()
  }

  private fun requiredReadCode(): CodeBlock {
    val checkedRaw = when {
      checksRequiredNull -> requiredDatabaseValueGetter(
        storageType = sqlStorageType,
        index = CodeBlock.of("index"),
        nullMessage = """Column "$columnName" was NULL"""
      )
      else -> rawReadCode(sqlStorageType)
    }
    return when {
      transformer == null -> checkedRaw
      transformer.decoderResultNullable -> transformer.requiredDeserializedValue(
        value = transformer.deserializedValueGetter(checkedRaw),
        propertyName = propertyName
      )
      else -> transformer.deserializedValueGetter(checkedRaw)
    }
  }
}

internal fun rawReadCode(sqlStorageType: SqlStorageType) = databaseValueGetter(
  storageType = sqlStorageType,
  index = CodeBlock.of("index")
)

internal fun nullableReadCode(
  sqlStorageType: SqlStorageType,
  transformer: TransformerElement?
) = when {
  transformer == null -> rawReadOrNullCode(sqlStorageType)
  transformer.decoderInputNullable -> transformer.deserializedValueGetter(rawReadOrNullCode(sqlStorageType))
  else -> nullableReadCode(
    sqlStorageType = sqlStorageType,
    decode = transformer::deserializedValueGetter
  )
}

internal fun nullableReadCode(
  sqlStorageType: SqlStorageType,
  decode: (CodeBlock) -> CodeBlock
) = when (val rawOrNull = nullableValueGetter(sqlStorageType)) {
  null -> nullOr(decode(rawReadCode(sqlStorageType)))
  else -> decodedOrNull(
    valueOrNull = rawOrNull,
    decode = decode
  )
}

private fun rawReadOrNullCode(sqlStorageType: SqlStorageType) =
  nullableValueGetter(sqlStorageType) ?: nullOr(rawReadCode(sqlStorageType))

private fun nullableValueGetter(sqlStorageType: SqlStorageType) = nullableDatabaseValueGetter(
  storageType = sqlStorageType,
  index = CodeBlock.of("index")
)

private fun nullOr(read: CodeBlock) = CodeBlock.of("(if (statement.isNull(index)) null else %L)", read)
