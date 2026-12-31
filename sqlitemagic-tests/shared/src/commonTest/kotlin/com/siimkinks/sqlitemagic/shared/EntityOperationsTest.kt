package com.siimkinks.sqlitemagic.shared

import androidx.sqlite.SQLiteException
import com.siimkinks.sqlitemagic.AuthorTable.Companion.AUTHOR
import com.siimkinks.sqlitemagic.Authors
import com.siimkinks.sqlitemagic.BookTable.Companion.BOOK
import com.siimkinks.sqlitemagic.Books
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_IGNORE
import com.siimkinks.sqlitemagic.INSERT
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.delete
import com.siimkinks.sqlitemagic.entity.EntityInsertResult
import com.siimkinks.sqlitemagic.entity.EntityPersistResult
import com.siimkinks.sqlitemagic.entity.EntityReplaceAllResult
import com.siimkinks.sqlitemagic.insert
import com.siimkinks.sqlitemagic.persist
import com.siimkinks.sqlitemagic.update
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal class EntityOperationsTest : DatabaseTest() {
  @Test
  fun `an object is inserted with its related object`() {
    val result = Book(
      title = "Notes",
      author = Author(name = "Ada")
    )
    .insert()
    .execute()

    assertEquals(
      expected = EntityInsertResult.Inserted(1),
      actual = result
    )
    assertEquals(
      expected = listOf(NOTES),
      actual = books()
    )
  }

  @Test
  fun `persist inserts a missing object and updates a stored one`() {
    val inserted = NOTES
      .persist()
      .execute()
    val changed = NOTES.copy(
      title = "Sketches",
      status = BookStatus.PUBLISHED
    )
    val updated = changed
      .persist()
      .execute()

    assertEquals(
      expected = listOf(
        EntityPersistResult.Inserted(1),
        EntityPersistResult.Updated
      ),
      actual = listOf(inserted, updated)
    )
    assertEquals(
      expected = listOf(changed),
      actual = books()
    )
  }

  @Test
  fun `update reports whether the object is stored`() {
    NOTES
      .insert()
      .execute()
    val changed = NOTES.copy(title = "Sketches")

    assertTrue(
      changed
        .update()
        .execute()
    )
    assertFalse(
      NOTES
        .copy(id = 7)
        .update()
        .execute()
    )
    assertEquals(
      expected = listOf(changed),
      actual = books()
    )
  }

  @Test
  fun `a failed bulk write stores nothing`() {
    assertFailsWith<SQLiteException> {
      Authors
        .insert(
          listOf(
            Author(name = "Ada"),
            Author(name = "Alan"),
            Author(name = "Ada")
          )
        )
        .execute()
    }

    assertEquals(
      expected = 0,
      actual = (SELECT FROM AUTHOR)
        .count()
        .execute()
    )
  }

  @Test
  fun `a conflict is ignored when the operation says so`() {
    val authors = listOf(Author(name = "Ada"), Author(name = "Ada"))
    val operations = authors.map {
      it.insert()
        .conflictAlgorithm(CONFLICT_IGNORE)
    }

    assertEquals(
      expected = listOf(
        EntityInsertResult.Inserted(1),
        EntityInsertResult.Ignored
      ),
      actual = operations.map { it.execute() }
    )
    assertEquals(
      expected = EntityPersistResult.Updated,
      actual = Author(name = "Ada")
        .persist()
        .byColumn(AUTHOR.NAME)
        .execute()
    )
  }

  @Test
  fun `replacing rows writes and deletes only what differs`() {
    val sketches = NOTES.copy(
      id = 2,
      title = "Sketches"
    )
    val letters = Book(
      id = 3,
      title = "Letters",
      author = Author(
        id = 2,
        name = "Alan"
      )
    )
    Books
      .persist(listOf(NOTES, sketches, letters))
      .execute()
    val changed = NOTES.copy(status = BookStatus.PUBLISHED)

    val results = List(2) {
      Books
        .replaceAll(listOf(changed))
        .where(BOOK.AUTHOR IS 1)
        .execute()
    }

    assertEquals(
      expected = listOf(
        EntityReplaceAllResult(
          inserted = 0,
          updated = 1,
          deleted = 1,
          unchanged = 0
        ),
        EntityReplaceAllResult(
          inserted = 0,
          updated = 0,
          deleted = 0,
          unchanged = 1
        )
      ),
      actual = results
    )
    assertEquals(
      expected = listOf(changed, letters),
      actual = books()
    )
  }

  @Test
  fun `deleting a parent deletes the rows that reference it`() {
    Books
      .persist(listOf(NOTES, NOTES.copy(id = 2)))
      .execute()

    val deleted = ADA
      .delete()
      .execute()

    assertEquals(
      expected = 1,
      actual = deleted
    )
    assertEquals(
      expected = emptyList(),
      actual = books()
    )
  }

  @Test
  fun `a row that references a missing row is rejected`() {
    assertFailsWith<SQLiteException> {
      (INSERT INTO BOOK)
        .COLUMNS(BOOK.TITLE, BOOK.AUTHOR)
        .VALUES("Notes", 7)
        .execute()
    }
  }

  private fun books() = (
    SELECT
        FROM BOOK
        ORDER_BY BOOK.ID.ASC()
  )
  .execute()

  private companion object {
    val ADA = Author(
      id = 1,
      name = "Ada"
    )

    val NOTES = Book(
      id = 1,
      title = "Notes",
      author = ADA
    )
  }
}
