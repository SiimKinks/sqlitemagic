package com.siimkinks.sqlitemagic.model

import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_COLUMN
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_NULLABLE_COLUMN
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_NULLABLE_INPUT_COLUMN
import com.siimkinks.sqlitemagic.GeneratedNames.METHOD_UNIQUE_COLUMN
import com.siimkinks.sqlitemagic.SqlStorageType
import com.siimkinks.sqlitemagic.WriterTypes.SQL_TYPE
import com.siimkinks.sqlitemagic.WriterTypes.UNIQUE_COLUMN
import com.siimkinks.sqlitemagic.transformer.TransformerElement
import com.siimkinks.sqlitemagic.utils.callCode
import com.siimkinks.sqlitemagic.utils.namedArgument
import com.siimkinks.sqlitemagic.writer.parameterEncodingPolicy
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName

internal fun scalarFieldProperty(
  ownerTypeArguments: List<TypeName>,
  fieldClass: ClassName,
  tableArgument: CodeBlock = THIS_TABLE,
  fieldName: String,
  columnName: String,
  position: Int? = null,
  propertyName: String,
  deserializedType: TypeName,
  sqlStorageType: SqlStorageType,
  transformer: TransformerElement?,
  isSqlNullable: Boolean,
  isModelPathNullable: Boolean,
  checksRequiredNull: Boolean
): PropertySpec {
  val read = ScalarFieldRead(
    deserializedType = deserializedType,
    sqlStorageType = sqlStorageType,
    transformer = transformer,
    isSqlNullable = isSqlNullable,
    checksRequiredNull = checksRequiredNull,
    columnName = columnName,
    propertyName = propertyName
  )
  val encoding = parameterEncodingPolicy(
    inputNullable = isModelPathNullable,
    encoderInputNullable = transformer?.encoderInputNullable == true,
    encodingNullable = transformer?.serializedTypeCanBeNull == true
  )
  val factory = when {
    tableArgument != THIS_TABLE || transformer?.encoderInputNullable == true -> null
    isSqlNullable -> METHOD_NULLABLE_COLUMN.takeIf {
      encoding.bypassesNull && transformer?.decoderInputNullable != true
    }
    checksRequiredNull || read.descriptorResultType.isNullable -> null
    encoding.bypassesNull -> METHOD_NULLABLE_INPUT_COLUMN
    encoding.nullable -> null
    fieldClass == UNIQUE_COLUMN -> METHOD_UNIQUE_COLUMN
    else -> METHOD_COLUMN
  }
  return PropertySpec
    .builder(
      name = fieldName,
      type = fieldClass.parameterizedBy(
        ownerTypeArguments + listOf(
          read.descriptorResultType,
          read.nullness,
          read.selectedType,
          deserializedType.copy(nullable = isModelPathNullable),
          encoding.nullness,
          encoding.parameterResultType(read.descriptorResultType)
        )
      )
    )
    .initializer(
      when (factory) {
        null -> callCode(
          callee = CodeBlock.of("%T", fieldClass),
          arguments = listOfNotNull(
            namedArgument("table", "%L", tableArgument),
            namedArgument("name", "%S", columnName),
            position?.let { namedArgument("position", "%L", it) },
            namedArgument("nullness", "%T", read.nullness),
            namedArgument("parameterEncoding", "%T.%N.%M()", SQL_TYPE, read.descriptorName, encoding.factory),
            namedArgument("selectedRead", "{ statement, index -> %L }", read.selectedRead)
          )
        )
        else -> CodeBlock.of("%N(%S, %T.%N)", factory, columnName, SQL_TYPE, read.descriptorName)
      }
    )
    .build()
}

internal val THIS_TABLE = CodeBlock.of("this")
