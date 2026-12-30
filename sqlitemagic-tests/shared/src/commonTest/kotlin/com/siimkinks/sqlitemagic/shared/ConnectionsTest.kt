package com.siimkinks.sqlitemagic.shared

import androidx.sqlite.execSQL
import com.siimkinks.sqlitemagic.AuthorTable.Companion.AUTHOR
import com.siimkinks.sqlitemagic.BookFtsTable.Companion.BOOK_FTS
import com.siimkinks.sqlitemagic.BookTable.Companion.BOOK
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.insert
import kotlin.test.Test
import kotlin.test.assertEquals

internal class ConnectionsTest : DatabaseTest() {
  @Test
  fun `a database keeps its rows when it is opened again`() {
    NOTES
      .insert()
      .execute()

    open {
      readerConnections(0)
    }

    assertEquals(
      expected = listOf(NOTES),
      actual = (SELECT FROM BOOK).execute()
    )
  }

  @Test
  fun `databases with different names are separate`() {
    NOTES
      .insert()
      .execute()
    val archive = builder()
      .name("archive.db")
      .openNewConnection()

    archive.use {
      Author(name = "Alan")
        .insert()
        .usingConnection(it)
        .execute()

      assertEquals(
        expected = listOf(listOf("Alan"), listOf("Ada")),
        actual = listOf(it, SqliteMagic.getDefaultConnection()).map { connection ->
          (
            SELECT
                COLUMN AUTHOR.NAME
                FROM AUTHOR
          )
          .usingConnection(connection)
          .execute()
        }
      )
    }
  }

  @Test
  fun `cleared data leaves working indexes`() {
    NOTES
      .insert()
      .execute()

    SqliteMagic
      .getDefaultConnection()
      .clearData()
    NOTES
      .insert()
      .execute()

    assertEquals(
      expected = listOf("Notes"),
      actual = (
        SELECT
            COLUMN BOOK.TITLE
            FROM BOOK
            WHERE (BOOK_FTS MATCH "note")
      )
      .execute()
    )
  }

  @Test
  fun `a version 1 database is upgraded with the scripts in the binary`() {
    createDatabase(
      1,
      """CREATE TABLE "author" ("id" INTEGER PRIMARY KEY AUTOINCREMENT, "name" TEXT NOT NULL UNIQUE)""",
      """CREATE TABLE "book" ("id" INTEGER PRIMARY KEY AUTOINCREMENT, "title" TEXT NOT NULL DEFAULT '', """ +
          """"author" INTEGER NOT NULL REFERENCES "author"("id") ON DELETE CASCADE)""",
      "INSERT INTO author VALUES (1, 'Ada')",
      "INSERT INTO book VALUES (1, 'Notes', 1)"
    )

    assertEquals(
      expected = listOf(NOTES),
      actual = (
        SELECT
            FROM BOOK
            WHERE (BOOK_FTS MATCH "note")
      )
      .execute()
    )
  }

  @Test
  fun `a database of a newer version is created again`() {
    createDatabase(
      7,
      "CREATE TABLE author (id TEXT)",
      "INSERT INTO author VALUES ('future')"
    )

    NOTES
      .insert()
      .execute()

    assertEquals(
      expected = listOf(NOTES),
      actual = (SELECT FROM BOOK).execute()
    )
  }

  private fun createDatabase(
    version: Int,
    vararg statements: String
  ) {
    val connection = driver.open("$directory/library.db")
    statements.forEach(connection::execSQL)
    connection.execSQL("PRAGMA user_version = $version")
    connection.close()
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
