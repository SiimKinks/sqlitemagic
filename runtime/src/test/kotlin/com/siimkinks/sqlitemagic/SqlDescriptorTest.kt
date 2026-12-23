package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLiteStatement
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.SqlType.BYTE
import com.siimkinks.sqlitemagic.SqlType.DOUBLE
import com.siimkinks.sqlitemagic.SqlType.FLOAT
import com.siimkinks.sqlitemagic.SqlType.LONG
import com.siimkinks.sqlitemagic.SqlType.NUMBER
import com.siimkinks.sqlitemagic.SqlType.STRING
import com.siimkinks.sqlitemagic.internal.CursorWindowReads
import com.siimkinks.sqlitemagic.internal.SqlStorage
import com.siimkinks.sqlitemagic.internal.ValueRead
import com.siimkinks.sqlitemagic.internal.getRequiredBlob
import com.siimkinks.sqlitemagic.internal.getRequiredDouble
import com.siimkinks.sqlitemagic.internal.getLongOrNull
import com.siimkinks.sqlitemagic.internal.getRequiredLong
import com.siimkinks.sqlitemagic.internal.getRequiredText
import com.siimkinks.sqlitemagic.internal.identity
import com.siimkinks.sqlitemagic.internal.nullBypassParameterEncoding
import com.siimkinks.sqlitemagic.internal.parameterEncoding
import com.siimkinks.sqlitemagic.internal.sql.ExpressionNode
import com.siimkinks.sqlitemagic.internal.sql.NativeValue
import com.siimkinks.sqlitemagic.internal.sql.SqlRenderingContext
import com.siimkinks.sqlitemagic.internal.sql.appendNativeLiteral
import com.siimkinks.sqlitemagic.internal.sql.bindNativeValue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.Mockito.mockingDetails
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

internal class SqlDescriptorTest {
  @Test
  fun `built-in values keep native storage`() {
    val values = listOf(
      7L.asValue().node to NativeValue.Integer(7L),
      3.asValue().node to NativeValue.Integer(3L),
      1.5.asValue().node to NativeValue.Real(1.5),
      "text".asValue().node to NativeValue.Text("text"),
      true.asValue().node to NativeValue.Integer(1L),
      null.asValue(STRING.nullBypassParameterEncoding()).node to NativeValue.Null
    )

    values.forEach { (node, expected) ->
      assertThat(node).isEqualTo(ExpressionNode.Bound(expected))
    }
    val byte = 7.toByte()
      .asValue()
      .node as ExpressionNode.Bound
    assertThat((byte.argument as NativeValue.Blob).value).isEqualTo(byteArrayOf(7))
  }

  @Test
  fun `owned blob is copied once at the host boundary`() {
    val bytes = byteArrayOf(1, 2)
    val expression = bytes.asValue()
    bytes[0] = 9
    val argument = (expression.node as ExpressionNode.Bound).argument as NativeValue.Blob
    val statement = mock<SQLiteStatement>()
    val bound = argumentCaptor<ByteArray>()

    bindNativeValue(
      statement = statement,
      index = 1,
      value = argument
    )

    assertThat(argument.value).isEqualTo(byteArrayOf(1, 2))
    verify(statement).bindBlob(
      index = eq(1),
      value = bound.capture()
    )
    assertThat(bound.firstValue).isSameInstanceAs(argument.value)
  }

  @Test
  fun `direct sentinel and contextual null reads stay distinct`() {
    var decodes = 0
    val descriptor = nullableDecodedType(
      storage = SqlStorage.STRING,
      encode = String::toString,
      decode = { value ->
        decodes++
        value ?: "sentinel"
      },
      encodingNullness = Required
    )
    val statement = mock<SQLiteStatement>()
    whenever(statement.isNull(0)).thenReturn(true)

    val direct = "NULL".expr(descriptor)
      .selectRead(statement, 0)
    val contextual = "NULL".expr(descriptor.nullable)
      .selectRead(statement, 0)
    assertThat(direct).isEqualTo("sentinel")
    assertThat(contextual).isNull()
    assertThat(decodes).isEqualTo(1)
  }

  @Test
  fun `required SQL may have a nullable decoder result`() {
    val descriptor = requiredDecodedType(
      storage = SqlStorage.STRING,
      encode = ::identity,
      decode = fun(_: String): String? = null,
      encodingNullness = SqlNullable
    )
    val statement = mock<SQLiteStatement>()
    whenever(statement.getText(0)).thenReturn("present")

    val actual = "'present'".expr(descriptor)
      .selectRead(statement, 0)
    assertThat(actual).isNull()
  }

  @Test
  fun `required built-in and transformer readers reject actual NULL while nullable reader bypasses it`() {
    val descriptor = requiredDecodedType(
      storage = SqlStorage.STRING,
      encode = ::identity,
      decode = ::identity,
      encodingNullness = Required
    )
    val statement = mock<SQLiteStatement>()
    whenever(statement.isNull(0)).thenReturn(true)

    mapOf<String, () -> Unit>(
      "LONG" to {
        "NULL".expr(LONG)
          .selectRead(statement, 0)
      },
      "transformer descriptor" to {
        "NULL".expr(descriptor)
          .selectRead(statement, 0)
      }
    ).forEach { (label, read) ->
      assertWithMessage(label)
        .that(sqlExceptionMessage(read))
        .isEqualTo("Required SQL result returned SQL NULL")
    }
    val actual = "NULL".expr(LONG.nullable)
      .selectRead(statement, 0)
    assertThat(actual).isNull()
  }

  @Test
  fun `nullable reads check SQL NULL once and read nullable TEXT in one call`() {
    data class ReadCase(
      val label: String,
      val read: ValueRead<Any?>,
      val expected: Any?,
      val calls: List<String>
    )

    val statement = mock<SQLiteStatement>(extraInterfaces = arrayOf(CursorWindowReads::class))
    whenever(statement.getLong(0)).thenReturn(7L)
    whenever(statement.getColumnType(0)).thenReturn(SQLITE_DATA_INTEGER)
    whenever(statement.getText(0)).thenReturn("raw")
    whenever((statement as CursorWindowReads).getTextOrNull(0)).thenReturn("text")
    whenever((statement as CursorWindowReads).getBlobOrNull(0)).thenReturn(byteArrayOf(7))
    val text = "x".expr(STRING)

    listOf(
      ReadCase(
        label = "required LONG expression",
        read = "x".expr(LONG)
          .nullable()
          .selectRead,
        expected = 7L,
        calls = listOf("isNull", "getLong")
      ),
      ReadCase(
        label = "required STRING expression",
        read = text
          .nullable()
          .selectRead,
        expected = "text",
        calls = listOf("getTextOrNull")
      ),
      ReadCase(
        label = "nullable LONG expression",
        read = "x".expr(LONG.nullable)
          .nullable()
          .selectRead,
        expected = 7L,
        calls = listOf("isNull", "getLong")
      ),
      ReadCase(
        label = "nullable BYTE expression",
        read = "x".expr(BYTE.nullable).selectRead,
        expected = 7.toByte(),
        calls = listOf("getBlobOrNull")
      ),
      ReadCase(
        label = "selected required STRING expression",
        read = ScalarSelection(
          expression = text,
          read = text.selectRead
        )
          .nullable()
          .createExecutionReader(SqlRenderingContext())
          .open(),
        expected = "text",
        calls = listOf("getTextOrNull")
      ),
      ReadCase(
        label = "NULLIF of a STRING expression",
        read = NULLIF(text, "y").selectRead,
        expected = "text",
        calls = listOf("getTextOrNull")
      ),
      ReadCase(
        label = "MAX of a STRING expression",
        read = MAX(text).selectRead,
        expected = "text",
        calls = listOf("getTextOrNull")
      ),
      ReadCase(
        label = "nullable form of a required transformer over TEXT",
        read = requiredDecodedType(
          storage = SqlStorage.STRING,
          encode = ::identity,
          decode = String::uppercase,
          encodingNullness = Required
        )
          .nullable
          .selectRead,
        expected = "TEXT",
        calls = listOf("getTextOrNull")
      ),
      ReadCase(
        label = "nullable form of a required transformer over INTEGER",
        read = requiredDecodedType(
          storage = SqlStorage.LONG,
          encode = ::identity,
          decode = Long::toString,
          encodingNullness = Required
        )
          .nullable
          .selectRead,
        expected = "7",
        calls = listOf("isNull", "getLong")
      ),
      ReadCase(
        label = "nullable form of a nullable-input transformer checks SQL NULL before decoding",
        read = nullableDecodedType(
          storage = SqlStorage.STRING,
          encode = ::identity,
          decode = { value: String? -> value?.uppercase() },
          encodingNullness = SqlNullable
        )
          .nullable
          .selectRead,
        expected = "RAW",
        calls = listOf("isNull", "getText")
      ),
      ReadCase(
        label = "nullable NUMBER expression",
        read = "x".expr(NUMBER)
          .nullable()
          .selectRead,
        expected = 7L,
        calls = listOf("getColumnType", "getLong")
      ),
      ReadCase(
        label = "nullable CAST AS TEXT",
        read = CAST("x".expr(STRING.nullable) AS TEXT).selectRead,
        expected = "text",
        calls = listOf("getTextOrNull")
      ),
      ReadCase(
        label = "nullable CAST AS NUMERIC",
        read = CAST("x".expr(LONG.nullable) AS NUMERIC).selectRead,
        expected = 7L,
        calls = listOf("getColumnType", "getLong")
      )
    ).forEach { case ->
      clearInvocations(statement)
      val value = case.read(statement, 0)

      assertWithMessage(case.label)
        .that(value to statement.callNames())
        .isEqualTo(case.expected to case.calls)
    }
  }

  @Test
  fun `required reads make one call for every value except a numeric zero and report the given message for NULL`() {
    data class ReadCase(
      val label: String,
      val read: (SQLiteStatement) -> Any,
      val value: Any,
      val presentCalls: List<String>,
      val nullCalls: List<String>
    )

    val message = "column was NULL"
    val cases = listOf(
      ReadCase(
        label = "non-zero INTEGER",
        read = {
          it.getRequiredLong(
            index = 0,
            nullMessage = message
          )
        },
        value = 7L,
        presentCalls = listOf("getLong"),
        nullCalls = listOf("getLong", "isNull")
      ),
      ReadCase(
        label = "non-zero REAL",
        read = {
          it.getRequiredDouble(
            index = 1,
            nullMessage = message
          )
        },
        value = 0.5,
        presentCalls = listOf("getDouble"),
        nullCalls = listOf("getDouble", "isNull")
      ),
      ReadCase(
        label = "TEXT",
        read = {
          it.getRequiredText(
            index = 2,
            nullMessage = message
          )
        },
        value = "text",
        presentCalls = listOf("getTextOrNull"),
        nullCalls = listOf("getTextOrNull")
      ),
      ReadCase(
        label = "BLOB",
        read = {
          it
              .getRequiredBlob(
                index = 3,
                nullMessage = message
              )
              .toList()
        },
        value = listOf<Byte>(1),
        presentCalls = listOf("getBlobOrNull"),
        nullCalls = listOf("getBlobOrNull")
      )
    )
    val present = mock<SQLiteStatement>(extraInterfaces = arrayOf(CursorWindowReads::class))
    whenever(present.getLong(0)).thenReturn(7L)
    whenever(present.getDouble(1)).thenReturn(0.5)
    whenever((present as CursorWindowReads).getTextOrNull(2)).thenReturn("text")
    whenever((present as CursorWindowReads).getBlobOrNull(3)).thenReturn(byteArrayOf(1))
    val sqlNull = mock<SQLiteStatement>(extraInterfaces = arrayOf(CursorWindowReads::class))
    whenever(sqlNull.isNull(any())).thenReturn(true)

    cases.forEach { case ->
      clearInvocations(present, sqlNull)
      val value = case.read(present)
      val failure = sqlExceptionMessage { case.read(sqlNull) }

      assertWithMessage(case.label)
        .that(listOf(value, present.callNames(), failure, sqlNull.callNames()))
        .isEqualTo(listOf(case.value, case.presentCalls, message, case.nullCalls))
    }
    val zero = mock<SQLiteStatement>()
    val zeroRead = zero.getRequiredLong(
      index = 0,
      nullMessage = message
    )
    assertThat(zeroRead to zero.callNames()).isEqualTo(0L to listOf("getLong", "isNull"))
  }

  @Test
  fun `required types and columns read a non-zero value in one call`() {
    data class ReadCase(
      val label: String,
      val type: ReadContract<*, *, Any?>,
      val expected: Any,
      val calls: List<String> = listOf("getLong")
    )

    val label = requiredDecodedType(
      storage = SqlStorage.LONG,
      encode = String::toLong,
      decode = Long::toString,
      encodingNullness = Required
    )
    val statement = mock<SQLiteStatement>()
    whenever(statement.getLong(0)).thenReturn(7L)
    val sqlNull = mock<SQLiteStatement>()
    whenever(sqlNull.isNull(0)).thenReturn(true)

    listOf(
      ReadCase(
        label = "built-in type",
        type = LONG,
        expected = 7L
      ),
      ReadCase(
        label = "transformer type",
        type = label,
        expected = "7"
      ),
      ReadCase(
        label = "column",
        type = Column(
          table = TestSchema.table,
          name = "label",
          nullness = Required,
          parameterEncoding = label.parameterEncoding(),
          selectedRead = label.nonNullRead
        ),
        expected = "7"
      ),
      ReadCase(
        label = "column compared with nullable values",
        type = Column(
          table = TestSchema.table,
          name = "id",
          nullness = Required,
          parameterEncoding = LONG.nullBypassParameterEncoding(),
          selectedRead = LONG.nonNullRead
        ),
        expected = 7L
      ),
      ReadCase(
        label = "column with its own read",
        type = Column(
          table = TestSchema.table,
          name = "id",
          nullness = Required,
          parameterEncoding = LONG.parameterEncoding(),
          selectedRead = SQLiteStatement::getLong
        ),
        expected = 7L,
        calls = listOf("isNull", "getLong")
      )
    ).forEach { case ->
      mapOf<String, (SQLiteStatement) -> Any?>(
        "readAs" to { case.type.columnRead(it, 0) },
        "rows.read" to {
          case.type.readValue(
            statement = it,
            index = 0
          )
        }
      ).forEach { (path, read) ->
        clearInvocations(statement)
        val value = read(statement)

        assertWithMessage("${case.label}, $path")
          .that(value to statement.callNames())
          .isEqualTo(case.expected to case.calls)
        assertWithMessage("${case.label}, $path, SQL NULL")
          .that(sqlExceptionMessage { read(sqlNull) })
          .isEqualTo("Required SQL result returned SQL NULL")
      }
    }
  }

  @Test
  fun `nullable key reads check SQL NULL only for a zero`() {
    data class ReadCase(
      val label: String,
      val stored: Long,
      val isSqlNull: Boolean,
      val expected: Long?,
      val calls: List<String>
    )

    val cases = listOf(
      ReadCase(
        label = "non-zero value",
        stored = 7L,
        isSqlNull = false,
        expected = 7L,
        calls = listOf("getLong")
      ),
      ReadCase(
        label = "zero",
        stored = 0L,
        isSqlNull = false,
        expected = 0L,
        calls = listOf("getLong", "isNull")
      ),
      ReadCase(
        label = "SQL NULL",
        stored = 0L,
        isSqlNull = true,
        expected = null,
        calls = listOf("getLong", "isNull")
      )
    )

    cases.forEach { case ->
      val statement = mock<SQLiteStatement>()
      whenever(statement.getLong(0)).thenReturn(case.stored)
      whenever(statement.isNull(0)).thenReturn(case.isSqlNull)
      val value = statement.getLongOrNull(0)

      assertWithMessage(case.label)
        .that(value to statement.callNames())
        .isEqualTo(case.expected to case.calls)
    }
  }

  @Test
  fun `SQL operand never enters a broad host encoder`() {
    var encodes = 0
    val descriptor: EncodingType<Any, Any, Required, Required> = requiredDecodedType(
      storage = SqlStorage.STRING,
      encode = { value: Any ->
        encodes++
        value.toString()
      },
      decode = ::identity,
      encodingNullness = Required
    )

    val failure = assertThrows(IllegalArgumentException::class.java) {
      1L.asValue()
        .asValue(descriptor)
    }

    assertThat(failure)
      .hasMessageThat()
      .isEqualTo("SQL expressions and queries are not host values")
    assertThat(encodes).isEqualTo(0)
  }

  @Test
  fun `literal encoding escapes strings and keeps blob bytes`() {
    data class LiteralCase(
      val label: String,
      val value: NativeValue,
      val expected: String
    )
    listOf(
      LiteralCase(
        label = "text with a quote",
        value = NativeValue.Text("O'Brien"),
        expected = "'O''Brien'"
      ),
      LiteralCase(
        label = "blob",
        value = NativeValue.Blob.copyOf(byteArrayOf(0, 127, -1)),
        expected = "X'007FFF'"
      ),
      LiteralCase(
        label = "text with a NUL character",
        value = NativeValue.Text("a\u0000b"),
        expected = "CAST(X'610062' AS TEXT)"
      )
    ).forEach { case ->
      assertWithMessage(case.label)
        .that(
          buildString {
            appendNativeLiteral(
              sql = this,
              value = case.value
            )
          }
        )
        .isEqualTo(case.expected)
    }
  }

  @Test
  fun `NaN is rejected at every encoding boundary`() {
    val doubleParameter = 0.0.asValue()
      .asParameter("double")
    val floatParameter = 0f.asValue()
      .asParameter("float")
    val cases: List<Pair<String, () -> Unit>> = listOf(
      "Double value" to { Double.NaN.asValue() },
      "Float value" to { Float.NaN.asValue() },
      "Double literal" to { Double.NaN.asLiteral() },
      "Float literal" to { Float.NaN.asLiteral() },
      "Double raw argument" to { "?".expr(DOUBLE, Double.NaN) },
      "Float raw argument" to { "?".expr(FLOAT, Float.NaN) },
      "Double parameter assignment" to { doubleParameter TO Double.NaN },
      "Float parameter assignment" to { floatParameter TO Float.NaN }
    )

    cases.forEach { (label, operation) ->
      assertWithMessage(label)
        .that(assertThrows(IllegalArgumentException::class.java, operation))
        .hasMessageThat()
        .isEqualTo("NaN cannot be encoded as a required SQL REAL value")
    }
  }

  @Test
  fun `infinite real literals render as numerals SQLite reads as infinity`() {
    val query = SELECT.COLUMNS(Double.POSITIVE_INFINITY.asLiteral(), Double.NEGATIVE_INFINITY.asLiteral())

    assertThat(query.compile().sql).isEqualTo("SELECT 9e999, -9e999")
    TestDatabase().use { database ->
      assertThat(query.rows(database)).isEqualTo(listOf(Row2(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)))
    }
  }

  @Test
  fun `NUMBER reads INTEGER and REAL results and rejects stored text`() {
    personDatabase().use { database ->
      val connection = database.connection
      val numbers = SELECT
        .RAW("SELECT age, age / 2.0 FROM person WHERE id = 1")
        .readAs(NUMBER, NUMBER)
        .usingConnection(connection)
        .execute()
      val text = SELECT
        .RAW("SELECT name FROM person WHERE id = 1")
        .readAs(NUMBER)
        .usingConnection(connection)

      assertThat(numbers).isEqualTo(listOf(Row2(36L, 18.0)))
      assertThat(assertThrows(IllegalStateException::class.java, text::execute))
        .hasMessageThat()
        .isEqualTo("NUMBER requires an INTEGER or REAL SQL result")
    }
  }
}

private fun SQLiteStatement.callNames() = mockingDetails(this)
  .invocations
  .map { it.method.name }
