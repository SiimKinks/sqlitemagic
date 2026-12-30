package com.siimkinks.sqlitemagic.shared

import com.siimkinks.sqlitemagic.AuthorSummaryTable.Companion.AUTHOR_SUMMARY
import com.siimkinks.sqlitemagic.AuthorTable.Companion.AUTHOR
import com.siimkinks.sqlitemagic.BookTable.Companion.BOOK
import com.siimkinks.sqlitemagic.COUNT
import com.siimkinks.sqlitemagic.INSERT
import com.siimkinks.sqlitemagic.NOCASE
import com.siimkinks.sqlitemagic.PARTITION_BY
import com.siimkinks.sqlitemagic.ROW_NUMBER
import com.siimkinks.sqlitemagic.Row2
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.SqlType.LONG
import com.siimkinks.sqlitemagic.UNION
import com.siimkinks.sqlitemagic.UPPER
import com.siimkinks.sqlitemagic.WITH
import com.siimkinks.sqlitemagic.asList
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

internal class QueriesTest : DatabaseTest() {
  @BeforeTest
  fun fill() {
    (INSERT INTO AUTHOR)
      .COLUMNS(AUTHOR.ID, AUTHOR.NAME)
      .VALUES(1, "Ada")
      .VALUES(2, "Alan")
      .VALUES(3, "Åsa")
      .execute()
    (INSERT INTO BOOK)
      .COLUMNS(BOOK.ID, BOOK.TITLE, BOOK.AUTHOR, BOOK.STATUS)
      .VALUES(1, "notes", 1, BookStatus.PUBLISHED)
      .VALUES(2, "100% sketches", 1, BookStatus.DRAFT)
      .VALUES(3, "Machines", 2, BookStatus.PUBLISHED)
      .execute()
  }

  @Test
  fun `joined rows are filtered and ordered`() = assertEquals(
    expected = listOf(Row2("Machines", "ALAN"), Row2("notes", "ADA")),
    actual = (
      SELECT
          .COLUMNS(BOOK.TITLE, UPPER(AUTHOR.NAME))
          FROM BOOK
          INNER_JOIN AUTHOR
          ON (BOOK.AUTHOR IS AUTHOR.ID)
          WHERE (BOOK.STATUS IS BookStatus.PUBLISHED)
          ORDER_BY (BOOK.TITLE COLLATE NOCASE).ASC()
    )
    .execute()
  )

  @Test
  fun `groups are read with their entities`() = assertEquals(
    expected = listOf(Row2(ADA, 2L), Row2(ALAN, 1L), Row2(ASA, 0L)),
    actual = (
      SELECT
          .COLUMNS(AUTHOR, COUNT(BOOK.ID))
          FROM AUTHOR
          LEFT_JOIN BOOK
          ON (BOOK.AUTHOR IS AUTHOR.ID)
          GROUP_BY AUTHOR.ID
          ORDER_BY AUTHOR.ID.ASC()
    )
    .execute()
  )

  @Test
  fun `a view reads its entities`() = assertEquals(
    expected = listOf(
      AuthorSummary(
        author = ADA,
        bookCount = 2
      ),
      AuthorSummary(
        author = ALAN,
        bookCount = 1
      )
    ),
    actual = (
      SELECT
          FROM AUTHOR_SUMMARY
          WHERE (AUTHOR_SUMMARY.BOOK_COUNT GREATER_THAN 0L)
    )
    .execute()
  )

  @Test
  fun `rows contain the lists of their queries`() {
    val titles = (
      SELECT
          COLUMN BOOK.TITLE
          FROM BOOK
          WHERE (BOOK.AUTHOR IS AUTHOR.ID)
          ORDER_BY BOOK.TITLE.ASC()
    )
    .asList()

    assertEquals(
      expected = listOf(
        Row2("Ada", listOf("100% sketches", "notes")),
        Row2("Alan", listOf("Machines")),
        Row2("Åsa", emptyList())
      ),
      actual = (
        SELECT
            .COLUMNS(AUTHOR.NAME, titles)
            FROM AUTHOR
            ORDER_BY AUTHOR.ID.ASC()
      )
      .execute()
    )
  }

  @Test
  fun `rows are numbered in a window`() = assertEquals(
    expected = listOf(Row2(2L, 1L), Row2(1L, 2L), Row2(3L, 1L)),
    actual = SELECT
      .COLUMNS(
        BOOK.ID,
        ROW_NUMBER() OVER PARTITION_BY(BOOK.AUTHOR)
          .ORDER_BY(BOOK.TITLE.ASC())
      )
      .FROM(BOOK)
      .ORDER_BY(BOOK.AUTHOR.ASC(), BOOK.TITLE.ASC())
      .execute()
  )

  @Test
  fun `a common table expression feeds the main query`() {
    val published = (
      SELECT
          DISTINCT BOOK.AUTHOR
          FROM BOOK
          WHERE (BOOK.STATUS IS BookStatus.PUBLISHED)
          AS "published"
    )
    .asCte()

    assertEquals(
      expected = listOf(ADA, ALAN),
      actual = WITH(published) { authors ->
        SELECT
          .FROM(AUTHOR)
          .INNER_JOIN(authors)
          .ON(AUTHOR.ID IS authors[BOOK.AUTHOR])
          .ORDER_BY(AUTHOR.ID.ASC())
      }
      .execute()
    )
  }

  @Test
  fun `a compound query orders the rows of its arms`() = assertEquals(
    expected = listOf("notes", "Machines", "Ada"),
    actual = (
      (
            SELECT
                COLUMN BOOK.TITLE
                FROM BOOK
                WHERE (BOOK.STATUS IS BookStatus.PUBLISHED)
          )
          UNION (
            SELECT
                COLUMN AUTHOR.NAME
                FROM AUTHOR
                WHERE (AUTHOR.ID IS 1)
          )
          ORDER_BY BOOK.TITLE.DESC()
    )
    .execute()
  )

  @Test
  fun `a pattern escapes its wildcards`() = assertEquals(
    expected = listOf("100% sketches"),
    actual = (
      SELECT
          COLUMN BOOK.TITLE
          FROM BOOK
          WHERE (BOOK.TITLE LIKE "%!%%" ESCAPE "!")
    )
    .execute()
  )

  @Test
  fun `a compiled plan runs with other values and terminals`() {
    val author = BOOK.AUTHOR.asParameter("author")
    val plan = (
      SELECT
          COLUMN BOOK.TITLE
          FROM BOOK
          WHERE (BOOK.AUTHOR IS author)
          ORDER_BY BOOK.TITLE.ASC()
    )
    .compile()

    assertEquals(
      expected = listOf(
        listOf("100% sketches", "notes"),
        listOf("Machines"),
        emptyList()
      ),
      actual = listOf(1L, 2L, 3L).map {
        plan.bind(author TO it)
          .execute()
      }
    )
    assertEquals(
      expected = listOf(2L, 1L, 0L),
      actual = listOf(1L, 2L, 3L).map {
        (
          SELECT
              FROM BOOK
              WHERE (BOOK.AUTHOR IS it)
        )
        .count()
        .execute()
      }
    )
    assertEquals(
      expected = "Machines",
      actual = (
        SELECT
            COLUMN BOOK.TITLE
            FROM BOOK
            ORDER_BY BOOK.ID.DESC()
      )
      .takeFirst()
      .execute()
    )
    assertEquals(
      expected = "notes",
      actual = (
        SELECT
            COLUMN BOOK.TITLE
            FROM BOOK
            ORDER_BY BOOK.ID.ASC()
      )
      .useRows(Sequence<String>::first)
    )
  }

  @Test
  fun `raw SQL is read with declared types`() = assertEquals(
    expected = listOf(3L, 4L, 5L),
    actual = SELECT
      .RAW(
        "WITH RECURSIVE n(i) AS (SELECT ? UNION ALL SELECT i + 1 FROM n WHERE i < ?) SELECT i FROM n",
        3,
        5
      )
      .readAs(LONG)
      .execute()
  )

  private companion object {
    val ADA = Author(
      id = 1,
      name = "Ada"
    )

    val ALAN = Author(
      id = 2,
      name = "Alan"
    )

    val ASA = Author(
      id = 3,
      name = "Åsa"
    )
  }
}
