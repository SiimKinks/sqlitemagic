package com.siimkinks.sqlitemagic.shared

import androidx.sqlite.SQLiteException
import com.siimkinks.sqlitemagic.AuthorTable.Companion.AUTHOR
import com.siimkinks.sqlitemagic.BookLogTable.Companion.BOOK_LOG
import com.siimkinks.sqlitemagic.BookTable.Companion.BOOK
import com.siimkinks.sqlitemagic.DELETE
import com.siimkinks.sqlitemagic.INSERT
import com.siimkinks.sqlitemagic.Row2
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.TRIGGER
import com.siimkinks.sqlitemagic.UPDATE
import com.siimkinks.sqlitemagic.asValue
import com.siimkinks.sqlitemagic.insert
import com.siimkinks.sqlitemagic.update
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

internal class TriggersTest : DatabaseTest() {
  @Test
  fun `a trigger runs for changed values`() {
    open {
      triggers(LOG_TITLE)
    }
    NOTES
      .insert()
      .execute()

    NOTES
      .update()
      .execute()
    NOTES
      .copy(title = "Sketches")
      .update()
      .execute()

    assertEquals(
      expected = listOf(
        BookLog(
          id = 1,
          bookId = 1,
          title = "Notes",
          score = 0.5
        )
      ),
      actual = (SELECT FROM BOOK_LOG).execute()
    )
  }

  @Test
  fun `a trigger rejects a change`() {
    open {
      triggers(KEEP_PUBLISHED)
    }
    NOTES
      .insert()
      .execute()

    assertFailsWith<SQLiteException> {
      (DELETE FROM BOOK).execute()
    }

    assertEquals(
      expected = listOf(NOTES),
      actual = (SELECT FROM BOOK).execute()
    )
  }

  @Test
  fun `values written into a trigger read back as they were written`() {
    val values = listOf(
      Row2("""ä€𝄞👩‍👩‍👧 "quoted" 'text' \ ? ; END""", 0.1),
      Row2("", Double.MIN_VALUE),
      Row2("\n", 1234.56),
      Row2("NEW.NAME", -1.0e-7),
      Row2("--", 123456789012345680.0)
    )
    val copyValues = TRIGGER("copy_values") AFTER INSERT ON AUTHOR BEGIN {
      values.map { (text, number) ->
        (INSERT INTO BOOK_LOG)
          .COLUMNS(BOOK_LOG.BOOK_ID, BOOK_LOG.TITLE, BOOK_LOG.SCORE)
          .VALUES(NEW.ID, text.asValue(), number.asValue())
      }
    }
    open {
      triggers(copyValues)
    }

    Author(name = "Ada")
      .insert()
      .execute()

    assertEquals(
      expected = values,
      actual = (
        SELECT
            .COLUMNS(BOOK_LOG.TITLE, BOOK_LOG.SCORE)
            FROM BOOK_LOG
            ORDER_BY BOOK_LOG.ID.ASC()
      )
      .execute()
    )
  }

  @Test
  fun `opening the database replaces its triggers`() {
    open {
      triggers(KEEP_PUBLISHED)
    }
    NOTES
      .insert()
      .execute()

    open {
      triggers(LOG_TITLE)
    }

    assertEquals(
      expected = 1,
      actual = (DELETE FROM BOOK).execute()
    )
  }

  private companion object {
    val NOTES = Book(
      id = 1,
      title = "Notes",
      author = Author(
        id = 1,
        name = "Ada"
      ),
      status = BookStatus.PUBLISHED
    )

    val LOG_TITLE = TRIGGER("log_title") AFTER UPDATE OF BOOK.TITLE ON BOOK WHEN {
      NEW.TITLE IS_DISTINCT_FROM OLD.TITLE
    } BEGIN {
      (INSERT INTO BOOK_LOG)
        .COLUMNS(BOOK_LOG.BOOK_ID, BOOK_LOG.TITLE, BOOK_LOG.SCORE)
        .VALUES(NEW.ID, OLD.TITLE, 0.5.asValue())
    }

    val KEEP_PUBLISHED = TRIGGER("keep_published") AFTER DELETE ON BOOK WHEN {
      OLD.STATUS IS BookStatus.PUBLISHED
    } BEGIN {
      RAISE(ABORT, "Published books are kept")
    }
  }
}
