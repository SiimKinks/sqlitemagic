package com.siimkinks.sqlitemagic.shared

import androidx.sqlite.SQLiteException
import com.siimkinks.sqlitemagic.BM25
import com.siimkinks.sqlitemagic.BookFtsTable.Companion.BOOK_FTS
import com.siimkinks.sqlitemagic.BookTable.Companion.BOOK
import com.siimkinks.sqlitemagic.Books
import com.siimkinks.sqlitemagic.HIGHLIGHT
import com.siimkinks.sqlitemagic.MATCHINFO
import com.siimkinks.sqlitemagic.MemoFtsTable.Companion.MEMO_FTS
import com.siimkinks.sqlitemagic.MemoTable.Companion.MEMO
import com.siimkinks.sqlitemagic.Memos
import com.siimkinks.sqlitemagic.OFFSETS
import com.siimkinks.sqlitemagic.Row2
import com.siimkinks.sqlitemagic.Row3
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.SNIPPET
import com.siimkinks.sqlitemagic.UPDATE
import com.siimkinks.sqlitemagic.delete
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

internal class FullTextSearchTest : DatabaseTest() {
  @Test
  fun `matches are ranked and highlighted`() {
    insertBooks("Notes on engines", "Engine", "Sketches")

    assertEquals(
      expected = listOf(Row2(2L, "[Engine]"), Row2(1L, "Notes on [engines]")),
      actual = (
        SELECT
            .COLUMNS(BOOK.ID, HIGHLIGHT(BOOK_FTS.TITLE, "[", "]"))
            FROM BOOK
            WHERE (BOOK_FTS MATCH "engine")
            ORDER_BY BM25(BOOK_FTS).ASC()
      )
      .execute()
    )
  }

  @Test
  fun `the index follows changes of its table`() {
    insertBooks("Notes", "Sketches")

    (
      UPDATE
          TABLE BOOK
          SET (BOOK.TITLE to "Engines")
          WHERE (BOOK.ID IS 1)
    )
    .execute()
    Book(
      id = 2,
      title = "Sketches",
      author = ADA
    )
    .delete()
    .execute()

    assertEquals(
      expected = listOf(emptyList(), emptyList(), listOf(1L)),
      actual = listOf("notes", "sketches", "engine")
        .map(::bookIds)
    )
    BOOK_FTS
      .integrityCheck()
      .execute()
  }

  @Test
  fun `typed text matches as words and never fails`() {
    insertBooks("Notes 👩‍👩‍👧 and OR", "東京 notes", "Sketches")

    assertEquals(
      expected = listOf(
        listOf(1L, 2L),
        listOf(1L),
        listOf(2L),
        emptyList(),
        emptyList()
      ),
      actual = listOf("not", "notes OR", "東京", """no "such* (""", " ").map {
        (
          SELECT
              COLUMN BOOK.ID
              FROM BOOK
              WHERE (
                BOOK_FTS MATCH BOOK_FTS.terms(
                  text = it,
                  prefix = true
                )
              )
              ORDER_BY BOOK.ID.ASC()
        )
        .execute()
      }
    )
    assertFailsWith<SQLiteException> {
      bookIds(""""unfinished""")
    }
  }

  @Test
  fun `an FTS4 index reports where it matches`() {
    Memos
      .insert(
        listOf(
          Memo(text = "Ärger mit Zügen"),
          Memo(text = "👩‍👩‍👧 reisen im Zug")
        )
      )
      .execute()

    assertEquals(
      expected = listOf(
        Row3(1L, "Ärger mit <Zügen>", "0 0 11 6"),
        Row3(2L, "👩‍👩‍👧 reisen im <Zug>", "0 0 29 3")
      ),
      actual = (
        SELECT
            .COLUMNS(
              MEMO.ID,
              SNIPPET(MEMO_FTS.TEXT, "<", ">", "…", 10),
              OFFSETS(MEMO_FTS)
            )
            FROM MEMO
            WHERE (
              MEMO_FTS MATCH MEMO_FTS.terms(
                text = "👩‍👩‍👧 zug",
                prefix = true
              )
            )
            ORDER_BY MEMO.ID.ASC()
      )
      .execute()
    )
    assertEquals(
      expected = listOf(1, 1, 1, 2, 2),
      actual = (
        SELECT
            COLUMN MATCHINFO(MEMO_FTS)
            FROM MEMO
            WHERE (MEMO_FTS MATCH "zug*")
            LIMIT 1
      )
      .execute()
      .single()
      .toList()
      .chunked(Int.SIZE_BYTES) {
        it.first()
          .toInt()
      }
    )
  }

  private fun insertBooks(vararg titles: String) = Books
    .persist(
      titles.mapIndexed { index, title ->
        Book(
          id = index + 1L,
          title = title,
          author = ADA
        )
      }
    )
    .execute()

  private fun bookIds(query: String) = (
    SELECT
        COLUMN BOOK.ID
        FROM BOOK
        WHERE (BOOK_FTS MATCH query)
  )
  .execute()

  private companion object {
    val ADA = Author(
      id = 1,
      name = "Ada"
    )
  }
}
