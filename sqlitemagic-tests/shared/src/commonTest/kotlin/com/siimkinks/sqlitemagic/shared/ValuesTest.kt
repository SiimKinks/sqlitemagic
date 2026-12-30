package com.siimkinks.sqlitemagic.shared

import androidx.sqlite.SQLiteException
import com.siimkinks.sqlitemagic.BookTable.Companion.BOOK
import com.siimkinks.sqlitemagic.INSERT
import com.siimkinks.sqlitemagic.ReadingTable.Companion.READING
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.ScalarsTable.Companion.SCALARS
import com.siimkinks.sqlitemagic.SessionValueTable.Companion.SESSION_VALUE
import com.siimkinks.sqlitemagic.SqlType.STRING
import com.siimkinks.sqlitemagic.insert
import com.siimkinks.sqlitemagic.persist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.uuid.Uuid

internal class ValuesTest : DatabaseTest() {
  @Test
  fun `values of every type read back as they were written`() {
    val rows = listOf(
      Scalars(
        id = Long.MIN_VALUE,
        text = "",
        long = Long.MIN_VALUE,
        int = Int.MIN_VALUE,
        short = Short.MIN_VALUE,
        byte = Byte.MIN_VALUE,
        boolean = false,
        double = Double.MIN_VALUE,
        float = Float.MIN_VALUE,
        bytes = byteArrayOf()
      ),
      Scalars(
        id = 0,
        text = null,
        long = null,
        int = null,
        short = null,
        byte = null,
        boolean = null,
        double = null,
        float = null,
        bytes = null
      ),
      Scalars(
        id = Long.MAX_VALUE,
        text = """ä€𝄞👩‍👩‍👧 "quoted" 'text' \ """ + "\n",
        long = Long.MAX_VALUE,
        int = Int.MAX_VALUE,
        short = Short.MAX_VALUE,
        byte = Byte.MAX_VALUE,
        boolean = true,
        double = Double.MAX_VALUE,
        float = Float.MAX_VALUE,
        bytes = byteArrayOf(Byte.MIN_VALUE, -1, 0, 1, Byte.MAX_VALUE)
      )
    )

    rows.forEach {
      it.insert()
        .execute()
    }

    assertEquals(
      expected = rows.map(Scalars::values),
      actual = (
        SELECT
            FROM SCALARS
            ORDER_BY SCALARS.ID.ASC()
      )
      .execute()
      .map(Scalars::values)
    )
  }

  @Test
  fun `transformed and embedded values read back as they were written`() {
    val finished = Reading(
      id = Uuid.random(),
      start = Position(
        page = 1,
        fraction = 0.1f
      ),
      end = Position(
        page = 7,
        fraction = 0.75f
      )
    )
    val started = finished.copy(
      id = Uuid.random(),
      end = null
    )

    finished
      .insert()
      .execute()
    started
      .insert()
      .execute()

    assertEquals(
      expected = listOf(finished, started),
      actual = listOf(finished, started).map {
        (
          SELECT
              FROM READING
              WHERE (READING.ID IS it.id)
        )
        .execute()
        .single()
      }
    )
  }

  @Test
  fun `a temporary table keeps its rows while the database is open`() {
    val value = SessionValue(
      id = 7,
      value = "token"
    )

    value
      .persist()
      .execute()

    assertEquals(
      expected = listOf(value),
      actual = (SELECT FROM SESSION_VALUE).execute()
    )
  }

  @Test
  fun `a stored value that its property cannot hold fails to read`() {
    INSERT
      .RAW("INSERT INTO author (name) VALUES ('Ada')")
      .execute()
    INSERT
      .RAW("INSERT INTO book (title, author, status) VALUES ('Notes', 1, 'LOST')")
      .execute()

    assertFailsWith<SQLiteException> {
      SELECT
        .RAW("SELECT NULL")
        .readAs(STRING)
        .execute()
    }

    assertFailsWith<IllegalArgumentException> {
      (SELECT FROM BOOK).execute()
    }
  }
}
