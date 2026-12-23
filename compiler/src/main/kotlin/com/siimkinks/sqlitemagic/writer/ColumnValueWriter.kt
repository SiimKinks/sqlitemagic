package com.siimkinks.sqlitemagic.writer

import com.siimkinks.sqlitemagic.SqlStorageType
import com.siimkinks.sqlitemagic.SqlStorageType.BOOLEAN
import com.siimkinks.sqlitemagic.SqlStorageType.BOXED_BYTE_ARRAY
import com.siimkinks.sqlitemagic.SqlStorageType.BYTE
import com.siimkinks.sqlitemagic.SqlStorageType.BYTE_ARRAY
import com.siimkinks.sqlitemagic.SqlStorageType.DOUBLE
import com.siimkinks.sqlitemagic.SqlStorageType.FLOAT
import com.siimkinks.sqlitemagic.SqlStorageType.INT
import com.siimkinks.sqlitemagic.SqlStorageType.LONG
import com.siimkinks.sqlitemagic.SqlStorageType.SHORT
import com.siimkinks.sqlitemagic.SqlStorageType.STRING
import com.siimkinks.sqlitemagic.WriterTypes.GET_BLOB_OR_NULL
import com.siimkinks.sqlitemagic.WriterTypes.GET_REQUIRED_BLOB
import com.siimkinks.sqlitemagic.WriterTypes.GET_REQUIRED_DOUBLE
import com.siimkinks.sqlitemagic.WriterTypes.GET_REQUIRED_LONG
import com.siimkinks.sqlitemagic.WriterTypes.GET_REQUIRED_TEXT
import com.siimkinks.sqlitemagic.WriterTypes.GET_TEXT_OR_NULL
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.joinToCode

internal fun databaseValueGetter(
  storageType: SqlStorageType,
  index: CodeBlock
) = when (storageType) {
  BYTE_ARRAY -> CodeBlock.of("statement.getBlob(%L)", index)
  BOXED_BYTE_ARRAY -> CodeBlock.of("statement.getBlob(%L).toTypedArray()", index)
  BYTE -> CodeBlock.of("statement.getBlob(%L)[0]", index)
  BOOLEAN -> CodeBlock.of("statement.getBoolean(%L)", index)
  DOUBLE -> CodeBlock.of("statement.getDouble(%L)", index)
  FLOAT -> CodeBlock.of("statement.getFloat(%L)", index)
  INT -> CodeBlock.of("statement.getInt(%L)", index)
  LONG -> CodeBlock.of("statement.getLong(%L)", index)
  SHORT -> CodeBlock.of("statement.getLong(%L).toShort()", index)
  STRING -> CodeBlock.of("statement.getText(%L)", index)
}

internal fun nullableDatabaseValueGetter(
  storageType: SqlStorageType,
  index: CodeBlock
) = when (storageType) {
  BYTE_ARRAY -> CodeBlock.of("statement.%M(%L)", GET_BLOB_OR_NULL, index)
  BOXED_BYTE_ARRAY -> CodeBlock.of("statement.%M(%L)?.toTypedArray()", GET_BLOB_OR_NULL, index)
  BYTE -> CodeBlock.of("statement.%M(%L)?.get(0)", GET_BLOB_OR_NULL, index)
  STRING -> CodeBlock.of("statement.%M(%L)", GET_TEXT_OR_NULL, index)
  else -> null
}

internal fun decodedOrNull(valueOrNull: CodeBlock, decode: (CodeBlock) -> CodeBlock) = CodeBlock.of(
  "%L?.let { stored -> %L }",
  valueOrNull,
  decode(CodeBlock.of("stored"))
)

internal fun requiredDatabaseValueGetter(
  storageType: SqlStorageType,
  index: CodeBlock,
  nullMessage: String? = null
): CodeBlock {
  val arguments = listOfNotNull(
    index,
    nullMessage?.let { CodeBlock.of("%S", it) }
  ).joinToCode()
  return when (storageType) {
    BYTE_ARRAY -> CodeBlock.of("statement.%M(%L)", GET_REQUIRED_BLOB, arguments)
    BOXED_BYTE_ARRAY -> CodeBlock.of("statement.%M(%L).toTypedArray()", GET_REQUIRED_BLOB, arguments)
    BYTE -> CodeBlock.of("statement.%M(%L)[0]", GET_REQUIRED_BLOB, arguments)
    BOOLEAN -> CodeBlock.of("(statement.%M(%L) != 0L)", GET_REQUIRED_LONG, arguments)
    DOUBLE -> CodeBlock.of("statement.%M(%L)", GET_REQUIRED_DOUBLE, arguments)
    FLOAT -> CodeBlock.of("statement.%M(%L).toFloat()", GET_REQUIRED_DOUBLE, arguments)
    INT -> CodeBlock.of("statement.%M(%L).toInt()", GET_REQUIRED_LONG, arguments)
    LONG -> CodeBlock.of("statement.%M(%L)", GET_REQUIRED_LONG, arguments)
    SHORT -> CodeBlock.of("statement.%M(%L).toShort()", GET_REQUIRED_LONG, arguments)
    STRING -> CodeBlock.of("statement.%M(%L)", GET_REQUIRED_TEXT, arguments)
  }
}
