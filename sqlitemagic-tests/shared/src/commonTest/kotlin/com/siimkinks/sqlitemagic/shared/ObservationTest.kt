package com.siimkinks.sqlitemagic.shared

import com.siimkinks.sqlitemagic.AuthorTable.Companion.AUTHOR
import com.siimkinks.sqlitemagic.BookFtsTable.Companion.BOOK_FTS
import com.siimkinks.sqlitemagic.BookLogTable.Companion.BOOK_LOG
import com.siimkinks.sqlitemagic.BookTable.Companion.BOOK
import com.siimkinks.sqlitemagic.DELETE
import com.siimkinks.sqlitemagic.INSERT
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.SelectQuery
import com.siimkinks.sqlitemagic.TRIGGER
import com.siimkinks.sqlitemagic.UPDATE
import com.siimkinks.sqlitemagic.asValue
import com.siimkinks.sqlitemagic.coroutines.await
import com.siimkinks.sqlitemagic.coroutines.observe
import com.siimkinks.sqlitemagic.coroutines.runQuery
import com.siimkinks.sqlitemagic.coroutines.withTransaction
import com.siimkinks.sqlitemagic.insert
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

internal class ObservationTest : DatabaseTest() {
  @Test
  fun `a query runs again after each committed change`() = runBlocking {
    val titles = observe(SELECT COLUMN BOOK.TITLE FROM BOOK ORDER_BY BOOK.TITLE.ASC())
    val matches = observe(
      SELECT
          COLUMN BOOK.TITLE
          FROM BOOK
          WHERE (BOOK_FTS MATCH "sketch")
    )

    assertEquals(
      expected = listOf(emptyList(), emptyList()),
      actual = listOf(titles.next(), matches.next())
    )
    NOTES
      .insert()
      .await()
    assertEquals(
      expected = listOf(listOf("Notes"), emptyList()),
      actual = listOf(titles.next(), matches.next())
    )
    assertFailsWith<IllegalStateException> {
      withTransaction {
        (DELETE FROM BOOK).await()
        error("roll back")
      }
    }
    (
      UPDATE
          TABLE BOOK
          SET (BOOK.TITLE to "Sketches")
    )
    .await()
    assertEquals(
      expected = listOf(listOf("Sketches"), listOf("Sketches")),
      actual = listOf(titles.next(), matches.next())
    )

    titles.cancel()
    matches.cancel()
  }

  @Test
  fun `a query runs again after changes made by the database`() = runBlocking {
    open {
      triggers(
        TRIGGER("log_delete") AFTER DELETE ON BOOK BEGIN {
          (INSERT INTO BOOK_LOG)
            .COLUMNS(BOOK_LOG.BOOK_ID, BOOK_LOG.TITLE, BOOK_LOG.SCORE)
            .VALUES(OLD.ID, OLD.TITLE, 0.0.asValue())
        }
      )
    }
    NOTES
      .insert()
      .await()
    val titles = observe(SELECT COLUMN BOOK.TITLE FROM BOOK)
    val log = observe(SELECT COLUMN BOOK_LOG.TITLE FROM BOOK_LOG)

    assertEquals(
      expected = listOf(listOf("Notes"), emptyList()),
      actual = listOf(titles.next(), log.next())
    )
    (DELETE FROM AUTHOR).await()
    assertEquals(
      expected = listOf(emptyList(), listOf("Notes")),
      actual = listOf(titles.next(), log.next())
    )

    titles.cancel()
    log.cancel()
  }

  private fun CoroutineScope.observe(
    query: SelectQuery<String, *>
  ) = query
    .observe()
    .runQuery()
    .produceIn(this)

  private suspend fun ReceiveChannel<List<String>>.next() = withTimeout(10.seconds) {
    receive()
  }

  private companion object {
    val NOTES = Book(
      id = 1,
      title = "Notes",
      author = Author(
        id = 1,
        name = "Ada"
      )
    )
  }
}
