package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.connection.awaitBlockedOrDone
import com.siimkinks.sqlitemagic.connection.databasePath
import com.siimkinks.sqlitemagic.internal.CursorWindowReads
import com.siimkinks.sqlitemagic.internal.queryLong
import com.siimkinks.sqlitemagic.internal.sql.compileViewDefinition
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import kotlin.concurrent.thread

private data class AuthorWithBooks(
  val author: Author,
  val books: List<Book>
)

private data class AuthorTitles(
  val name: String,
  val titles: List<String>
)

@RunWith(Parameterized::class)
internal class ListValueSelectTest(private val kind: DriverKind) {
  @get:Rule
  val folder = TemporaryFolder()

  private val authorCount = 37

  private val executed = mutableListOf<String>()

  private val driver = RecordingDriver(
    executed = executed,
    kind = kind
  )

  private fun library() = libraryDatabase(driver = driver)

  private fun manyBooksDatabase() = library().apply {
    execSQL("DELETE FROM author")
    execSQL("DELETE FROM book")
    execSQL(
      "WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM n WHERE x < $authorCount) " +
          "INSERT INTO author SELECT x, 'author ' || x, x % 3 FROM n"
    )
    execSQL(
      "WITH RECURSIVE n(x) AS (SELECT 0 UNION ALL SELECT x + 1 FROM n WHERE x < 149) " +
          "INSERT INTO book SELECT 1000 - x, 'title ' || (x % 7), x * x % $authorCount + 1 FROM n"
    )
  }

  @Test
  fun `a list has the rows that its query returns for each row`() {
    val writer = AUTHOR AS "writer"
    val shapes = listOf<Pair<String, (SqlExpression<Long, Required, Long>) -> SelectQuery<*, *>>>(
      "entities in insertion order" to { SELECT FROM BOOK WHERE (BOOK.AUTHOR IS it) },
      "deep entities" to { (SELECT FROM BOOK WHERE (BOOK.AUTHOR IS it) ORDER_BY BOOK.ID.ASC()).queryDeep() },
      "one column, ordered with ties" to {
        SELECT COLUMN BOOK.TITLE FROM BOOK WHERE (BOOK.AUTHOR IS it) ORDER_BY BOOK.TITLE.DESC()
      },
      "distinct values" to {
        SELECT DISTINCT BOOK.TITLE FROM BOOK WHERE (BOOK.AUTHOR IS it) ORDER_BY BOOK.TITLE.ASC()
      },
      "a limit" to { SELECT FROM BOOK WHERE (BOOK.AUTHOR IS it) ORDER_BY BOOK.ID.DESC() LIMIT 2 },
      "a limit and an offset" to {
        SELECT FROM BOOK WHERE (BOOK.AUTHOR IS it) ORDER_BY BOOK.ID.DESC() LIMIT 2 OFFSET 1
      },
      "an aggregate, which always has a row" to {
        SELECT.COLUMNS(COUNT(), MIN(BOOK.TITLE)) FROM BOOK WHERE (BOOK.AUTHOR IS it)
      },
      "groups" to {
        (SELECT.COLUMNS(BOOK.TITLE, COUNT()) FROM BOOK WHERE (BOOK.AUTHOR IS it)
            GROUP_BY BOOK.TITLE ORDER_BY BOOK.TITLE.ASC())
      },
      "a window function" to {
        (SELECT.COLUMNS(BOOK.ID, ROW_NUMBER() OVER ORDER_BY(BOOK.TITLE.ASC(), BOOK.ID.ASC())) FROM BOOK
            WHERE (BOOK.AUTHOR IS it))
      },
      "a compound" to {
        ((SELECT COLUMN BOOK.ID FROM BOOK WHERE (BOOK.AUTHOR IS it)) UNION_ALL
            (SELECT COLUMN writer.ID FROM writer WHERE (writer.ID LESS_THAN it)))
      },
      "a derived source" to { author ->
        val titles = SELECT.COLUMNS(BOOK.TITLE, BOOK.ID) FROM BOOK WHERE (BOOK.AUTHOR IS author) AS "titles"
        SELECT COLUMN titles[BOOK.TITLE] FROM titles ORDER_BY titles[BOOK.ID].ASC()
      },
      "a common table expression" to { author ->
        WITH(SELECT FROM BOOK WHERE (BOOK.AUTHOR IS author)) { books ->
          SELECT COLUMN books[BOOK.TITLE] FROM books ORDER_BY books[BOOK.ID].ASC()
        }
      },
      "a nested subquery" to { author ->
        (SELECT COLUMN writer.NAME FROM writer
            WHERE EXISTS(SELECT FROM BOOK WHERE ((BOOK.AUTHOR IS writer.ID) AND (writer.ID IS author))))
      },
      "the value of the row and an argument" to {
        SELECT.COLUMNS(it, BOOK.ID) FROM BOOK WHERE ((BOOK.AUTHOR IS it) AND (BOOK.TITLE IS_NOT "title 3"))
      },
      "arguments for only a few rows in one statement" to {
        SELECT COLUMN BOOK.ID FROM BOOK WHERE ((BOOK.AUTHOR IS it) AND (BOOK.ID IN (800L..1100L).toList()))
      },
      "arguments for only one row in one statement" to {
        SELECT COLUMN BOOK.ID FROM BOOK WHERE ((BOOK.AUTHOR IS it) AND (BOOK.ID IN (500L..1100L).toList()))
      }
    )

    manyBooksDatabase().use { database ->
      for ((label, shape) in shapes) {
        val rows = (SELECT.COLUMNS(AUTHOR.ID, shape(AUTHOR.ID).asList()) FROM AUTHOR ORDER_BY AUTHOR.ID.DESC())
          .rows(database)
        val byHand = (authorCount.toLong() downTo 1L).map { id ->
          Row2(id, shape(id.asValue()).rows(database))
        }

        assertWithMessage(label)
          .that(rows)
          .isEqualTo(byHand)
      }
    }
  }

  @Test
  fun `lists fit every kind of row`() {
    val titles = (SELECT COLUMN BOOK.TITLE FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID) ORDER_BY BOOK.TITLE.ASC())
      .asList()
    val bookIds = (SELECT COLUMN BOOK.ID FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID) ORDER_BY BOOK.ID.ASC())
      .mapTo(::MappedId)
      .asList()
    val ownBooks = (SELECT FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID) ORDER_BY BOOK.ID.ASC()).asList()
    val shallow = books(shallow = true)
    val notes = Book(
      id = 4L,
      title = "Notes",
      author = shallow[0].author
    )
    val cases = listOf<Triple<String, SelectQuery<*, *>, List<Any?>>>(
      Triple(
        first = "a typed row",
        second = SELECT.COLUMNS(titles, AUTHOR.NAME) FROM AUTHOR ORDER_BY AUTHOR.ID.ASC(),
        third = listOf(
          Row2(listOf("Dune", "Notes"), "Ada"),
          Row2(listOf("Emma"), "Grace"),
          Row2(listOf("Kernel"), "Linus")
        )
      ),
      Triple(
        first = "an entity and its list, mapped with a function",
        second = (SELECT.COLUMNS(AUTHOR, ownBooks) FROM AUTHOR ORDER_BY AUTHOR.ID.ASC()).mapTo(::AuthorWithBooks),
        third = listOf(
          AuthorWithBooks(
            author = shallow[0].author,
            books = listOf(shallow[0], notes)
          ),
          AuthorWithBooks(
            author = shallow[1].author,
            books = listOf(shallow[1])
          ),
          AuthorWithBooks(
            author = shallow[2].author,
            books = listOf(shallow[2])
          )
        )
      ),
      Triple(
        first = "a wide row, mapped from its live values",
        second = (SELECT.COLUMNS(outputs = arrayOf(AUTHOR.NAME, titles)) FROM AUTHOR ORDER_BY AUTHOR.ID.ASC())
          .mapTo { row ->
            AuthorTitles(
              name = row[AUTHOR.NAME],
              titles = row[titles]
            )
          },
        third = listOf(
          AuthorTitles(
            name = "Ada",
            titles = listOf("Dune", "Notes")
          ),
          AuthorTitles(
            name = "Grace",
            titles = listOf("Emma")
          ),
          AuthorTitles(
            name = "Linus",
            titles = listOf("Kernel")
          )
        )
      ),
      Triple(
        first = "several lists between other values",
        second = SELECT.COLUMNS(AUTHOR.ID, titles, AUTHOR, bookIds) FROM AUTHOR WHERE (AUTHOR.ID IS 1L),
        third = listOf(
          Row4(1L, listOf("Dune", "Notes"), shallow[0].author, listOf(MappedId(1L), MappedId(4L)))
        )
      ),
      Triple(
        first = "the first row only",
        second = SELECT.COLUMNS(titles, AUTHOR.NAME) FROM AUTHOR ORDER_BY AUTHOR.ID.DESC() LIMIT 1,
        third = listOf(Row2(listOf("Kernel"), "Linus"))
      ),
      Triple(
        first = "no rows",
        second = SELECT.COLUMNS(titles, AUTHOR.NAME) FROM AUTHOR WHERE (AUTHOR.ID IS 9L),
        third = emptyList()
      )
    )

    libraryDatabaseWithNotes(driver).use { database ->
      for ((label, query, rows) in cases) {
        assertWithMessage(label)
          .that(query.rows(database))
          .isEqualTo(rows)
        assertWithMessage("$label with useRows")
          .that(query.usingConnection(database.connection).useRows { it.toList() })
          .isEqualTo(rows)
        assertWithMessage("$label with takeFirst")
          .that(
            query
              .usingConnection(database.connection)
              .takeFirst()
              .execute()
          )
          .isEqualTo(rows.firstOrNull())
        assertWithMessage("$label with count")
          .that(
            query
              .usingConnection(database.connection)
              .count()
              .execute()
          )
          .isEqualTo(rows.size)
      }
    }
  }

  @Test
  fun `a selected row of only lists reads them by instance`() {
    val titles = (SELECT COLUMN BOOK.TITLE FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID)).asList()
    val names = (SELECT COLUMN PUBLISHER.NAME FROM PUBLISHER WHERE (PUBLISHER.ID IS AUTHOR.PUBLISHER)).asList()
    val query = SELECT.COLUMNS(outputs = arrayOf(titles, names)) FROM AUTHOR ORDER_BY AUTHOR.ID.ASC()

    val rows = query.rowsIn(::library)

    assertThat(rows.map { it[titles] to it[names] })
      .containsExactly(
        listOf("Dune") to listOf("Tor"),
        listOf("Emma") to emptyList<String?>(),
        listOf("Kernel") to listOf(null)
      )
      .inOrder()
    assertThat(
      assertThrows(IllegalArgumentException::class.java) {
        rows[0][(SELECT COLUMN BOOK.TITLE FROM BOOK).asList()]
      }
    )
      .hasMessageThat()
      .isEqualTo("The list was not selected; read it with the ListValue instance that is selected")
  }

  @Test
  fun `lists nest and read the rows of every enclosing query`() {
    val coauthors = AUTHOR AS "coauthor"
    val sameTitles = (SELECT.COLUMNS(BOOK.ID, AUTHOR.NAME) FROM BOOK
        WHERE ((BOOK.AUTHOR IS AUTHOR.ID) AND (AUTHOR.PUBLISHER IS PUBLISHER.ID) AND (PUBLISHER.NAME IS_NOT "x"))
        ORDER_BY BOOK.ID.ASC())
      .asList()
    val authors = (SELECT.COLUMNS(AUTHOR.NAME, sameTitles) FROM AUTHOR
        WHERE (AUTHOR.PUBLISHER IS PUBLISHER.ID) ORDER_BY AUTHOR.ID.ASC())
      .asList()
    val query = SELECT.COLUMNS(PUBLISHER.NAME, authors) FROM PUBLISHER ORDER_BY PUBLISHER.ID.ASC()

    libraryDatabaseWithNotes(driver).use { database ->
      assertThat(query.rows(database)).isEqualTo(
        listOf(
          Row2("Tor", listOf(Row2("Ada", listOf(Row2(1L, "Ada"), Row2(4L, "Ada"))))),
          Row2(null, listOf(Row2("Linus", emptyList<Any>())))
        )
      )
    }
    manyBooksDatabase().use { database ->
      val books = (SELECT.COLUMNS(BOOK.ID, PUBLISHER.ID) FROM BOOK
          WHERE ((BOOK.AUTHOR IS coauthors.ID) AND (coauthors.PUBLISHER IS PUBLISHER.ID)) ORDER_BY BOOK.ID.ASC())
      val writers = (SELECT.COLUMNS(coauthors.ID, books.asList()) FROM coauthors
          WHERE (coauthors.PUBLISHER IS PUBLISHER.ID) ORDER_BY coauthors.ID.ASC())
      val booksOf = (SELECT.COLUMNS(BOOK.ID, BOOK.AUTHOR) FROM BOOK ORDER_BY BOOK.ID.ASC())
        .rows(database)
        .groupBy(Row2<Long, Long>::second)

      assertThat(
        (SELECT.COLUMNS(PUBLISHER.ID, writers.asList()) FROM PUBLISHER ORDER_BY PUBLISHER.ID.ASC()).rows(database)
      ).isEqualTo(
        listOf(1L, 2L).map { publisher ->
          Row2(
            publisher,
            (1L..authorCount)
              .filter { it % 3 == publisher }
              .map { author ->
                Row2(author, booksOf[author].orEmpty().map { Row2(it.first, publisher) })
              }
          )
        }
      )
    }
  }

  @Test
  fun `columns that lists read are selected once`() {
    val ids = (SELECT COLUMN BOOK.ID FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID)).asList()
    val byName = (SELECT COLUMN PERSON.ID FROM PERSON
        WHERE ((PERSON.NAME IS AUTHOR.NAME) OR (PERSON.ID IS AUTHOR.ID)))
      .asList()
    val publishers = (SELECT COLUMN PUBLISHER.NAME FROM PUBLISHER WHERE (PUBLISHER.ID IS AUTHOR.PUBLISHER)).asList()
    val shelf = SELECT.COLUMNS(AUTHOR.NAME, AUTHOR.ID) FROM AUTHOR AS "shelf"
    val ofShelf = (SELECT COLUMN BOOK.ID FROM BOOK WHERE (BOOK.AUTHOR IS shelf[AUTHOR.ID])).asList()
    val cases = listOf(
      Triple(
        first = "a selected column",
        second = SELECT.COLUMNS(AUTHOR.ID, ids) FROM AUTHOR,
        third = """SELECT "author"."id" FROM "main"."author""""
      ),
      Triple(
        first = "a column of a selected entity",
        second = SELECT.COLUMNS(ids, AUTHOR) FROM AUTHOR,
        third = """SELECT "author"."id", "author"."name", "author"."publisher" FROM "main"."author""""
      ),
      Triple(
        first = "a column of an entity that a selected entity joins",
        second = SELECT.COLUMNS(BOOK, publishers) FROM BOOK,
        third = (SELECT FROM BOOK)
          .compile()
          .sql
      ),
      Triple(
        first = "a column that is not selected",
        second = SELECT.COLUMNS(ids, AUTHOR.NAME) FROM AUTHOR,
        third = """SELECT "author"."name", "author"."id" FROM "main"."author""""
      ),
      Triple(
        first = "columns of two lists",
        second = SELECT.COLUMNS(byName, ids) FROM AUTHOR,
        third = """SELECT "author"."name", "author"."id" FROM "main"."author""""
      ),
      Triple(
        first = "a list that reads no column",
        second = SELECT.COLUMNS(outputs = arrayOf((SELECT COLUMN BOOK.ID FROM BOOK).asList())) FROM AUTHOR,
        third = """SELECT NULL FROM "main"."author""""
      ),
      Triple(
        first = "a selected column of a derived source",
        second = SELECT.COLUMNS(shelf[AUTHOR.ID], ofShelf) FROM shelf,
        third = """SELECT "shelf"."author.id" FROM (SELECT "author"."name" AS "author.name", "author"."id" AS """ +
            """"author.id" FROM "main"."author") AS "shelf""""
      )
    )

    library().use { database ->
      for ((label, query, sql) in cases) {
        assertWithMessage(label)
          .that(query.compile().sql)
          .isEqualTo(sql)
        assertWithMessage(label)
          .that(query.rows(database))
          .hasSize(3)
      }
    }
  }

  @Test
  fun `the entity of a derived source gives its columns to a list`() {
    val rows = SELECT.COLUMNS(AUTHOR, (AUTHOR.ID + 1L) AS "next") FROM AUTHOR AS "rows"
    val writer = rows[AUTHOR]
    val titles = (SELECT COLUMN BOOK.TITLE FROM BOOK WHERE (BOOK.AUTHOR IS rows[AUTHOR.ID])).asList()

    library().use { database ->
      assertThat((SELECT.COLUMNS(writer, titles) FROM rows ORDER_BY rows[AUTHOR.ID].ASC()).rows(database))
        .isEqualTo(books(shallow = true).map { Row2(it.author, listOf(it.title)) })
    }
  }

  @Test
  fun `a list reads a joined table rather than the related entities of a derived source`() {
    val rows = SELECT.COLUMNS(BOOK, (BOOK.ID + 1L) AS "next") FROM BOOK AS "rows"
    val titles = (SELECT COLUMN BOOK.TITLE FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID)).asList()
    val shallow = books(shallow = true)

    assertThat(
      (SELECT.COLUMNS(rows[BOOK], AUTHOR.nullable(), titles) FROM rows
          LEFT_JOIN AUTHOR ON ((AUTHOR.ID IS rows[BOOK.AUTHOR]) AND (AUTHOR.NAME IS "Ada"))
          ORDER_BY rows[BOOK.ID].ASC())
        .rowsIn(::library)
    )
      .containsExactly(
        Row3(shallow[0], shallow[0].author, listOf("Dune")),
        Row3(shallow[1], null, emptyList<String>()),
        Row3(shallow[2], null, emptyList<String>())
      )
      .inOrder()
    assertThat(
      assertThrows(IllegalArgumentException::class.java) {
        (SELECT.DISTINCT(rows[BOOK], titles) FROM rows
            INNER_JOIN AUTHOR ON (AUTHOR.ID IS_NOT rows[BOOK.AUTHOR]))
          .compile()
      }
    )
      .hasMessageThat()
      .startsWith("""A list of a SELECT DISTINCT uses "author"."id", which is not selected""")
  }

  @Test
  fun `a query without a source selects lists`() {
    val names = (SELECT COLUMN AUTHOR.NAME FROM AUTHOR ORDER_BY AUTHOR.ID.ASC()).asList()
    val titles = (SELECT COLUMN BOOK.TITLE FROM BOOK ORDER_BY BOOK.ID.ASC()).asList()

    assertThat(SELECT.COLUMNS(names, 7L.asValue(), titles).rowsIn(::library))
      .containsExactly(Row3(listOf("Ada", "Grace", "Linus"), 7L, listOf("Dune", "Emma", "Kernel")))
  }

  @Test
  fun `a list reads a table that its enclosing query joins automatically`() {
    val publishers = (SELECT COLUMN PUBLISHER.NAME FROM PUBLISHER WHERE (PUBLISHER.ID IS AUTHOR.PUBLISHER)).asList()
    val shallow = books(shallow = true)

    assertThat((SELECT.COLUMNS(BOOK, publishers) FROM BOOK ORDER_BY BOOK.ID.ASC()).rowsIn(::library))
      .containsExactly(
        Row2(shallow[0], listOf("Tor")),
        Row2(shallow[1], emptyList<String?>()),
        Row2(shallow[2], listOf(null))
      )
      .inOrder()
  }

  @Test
  fun `an observed query stops loading lists when it is disposed`() {
    manyBooksDatabase().use { database ->
      val titles = (SELECT COLUMN BOOK.TITLE FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID)).asList()
      val authors = SELECT.COLUMNS(AUTHOR.ID, titles) FROM AUTHOR
      var mapped = 0
      val plan = authors
        .mapTo { _, _ -> mapped++ }
        .compile()

      executed.clear()
      plan.run(database.connection) { mapped > 0 }

      assertThat(mapped).isEqualTo(1)
      assertThat(executed).hasSize(2)
    }
  }

  @Test
  fun `useRows that stops early loads no lists beyond the rows of one statement`() {
    manyBooksDatabase().use { database ->
      val titles = (SELECT COLUMN BOOK.TITLE FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID)).asList()
      val authors = SELECT.COLUMNS(AUTHOR.ID, titles) FROM AUTHOR

      for (rows in listOf(1, 2, 17)) {
        executed.clear()
        authors
          .usingConnection(database.connection)
          .useRows { it.take(rows).toList() }

        assertWithMessage("$rows rows")
          .that(executed)
          .hasSize(1 + listStatements(rows))
      }
    }
  }

  @Test
  fun `a row that an outer join leaves empty has no rows in its list`() {
    val titles = (SELECT COLUMN BOOK.TITLE FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID)).asList()
    val query = (SELECT.COLUMNS(PUBLISHER.ID, AUTHOR.nullable(), titles) FROM PUBLISHER
        LEFT_JOIN AUTHOR ON ((AUTHOR.PUBLISHER IS PUBLISHER.ID) AND (AUTHOR.NAME IS "Ada"))
        ORDER_BY PUBLISHER.ID.ASC())

    assertThat(query.rowsIn(::library))
      .containsExactly(
        Row3(1L, books(shallow = true)[0].author, listOf("Dune")),
        Row3(2L, null, emptyList<String>())
      )
      .inOrder()
  }

  @Test
  fun `parameters bind in rows and lists`() {
    val title = BOOK.TITLE.asParameter("title")
    val name = AUTHOR.NAME.asParameter("name")
    val others = (SELECT COLUMN BOOK.TITLE FROM BOOK
        WHERE ((BOOK.AUTHOR IS AUTHOR.ID) AND (BOOK.TITLE IS_NOT title) AND (BOOK.TITLE IS_NOT name)))
      .asList()
    val shared = (SELECT.COLUMNS(AUTHOR.NAME, others) FROM AUTHOR WHERE (AUTHOR.NAME IS_NOT name)
        ORDER_BY AUTHOR.ID.ASC())

    libraryDatabaseWithNotes(driver).use { database ->
      val compiled = shared
        .usingConnection(database.connection)
        .compile()

      assertThat(
        listOf("Dune", "Emma").map {
          compiled
            .bind(name TO "Linus", title TO it)
            .execute()
        }
      ).isEqualTo(
        listOf(
          listOf(Row2("Ada", listOf("Notes")), Row2("Grace", listOf("Emma"))),
          listOf(Row2("Ada", listOf("Dune", "Notes")), Row2("Grace", emptyList()))
        )
      )
      assertThat(assertThrows(IllegalArgumentException::class.java) { compiled.bind(name TO "Ada") })
        .hasMessageThat()
        .isEqualTo("Missing parameter 'title'")
    }
  }

  @Test
  fun `a list reads the common table expressions of its enclosing query`() {
    val query = WITH(SELECT FROM BOOK WHERE (BOOK.TITLE IS_NOT "Emma")) { books ->
      val authors = SELECT COLUMN books[BOOK.AUTHOR] FROM books
      val titles = SELECT COLUMN books[BOOK.TITLE] FROM books WHERE (books[BOOK.AUTHOR] IS AUTHOR.ID)
      SELECT.COLUMNS(AUTHOR.NAME, titles.asList()) FROM AUTHOR WHERE (AUTHOR.ID IN authors) ORDER_BY AUTHOR.ID.ASC()
    }

    assertThat(query.rowsIn(::library))
      .containsExactly(Row2("Ada", listOf("Dune")), Row2("Linus", listOf("Kernel")))
      .inOrder()
  }

  @Test
  fun `a common table expression keeps its own sources in a list`() {
    val query = WITH(SELECT COLUMN AUTHOR.NAME FROM BOOK) { names ->
      val written = SELECT COLUMN names[AUTHOR.NAME] FROM names ORDER_BY names[AUTHOR.NAME].ASC()
      val nested = SELECT.COLUMNS(BOOK.ID, written.asList()) FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID)
      SELECT.COLUMNS(AUTHOR.ID, written.asList(), nested.asList()) FROM AUTHOR WHERE (AUTHOR.ID LESS_THAN 3L)
    }
    val names = listOf("Ada", "Grace", "Linus")

    assertThat(query.rowsIn(::library))
      .containsExactly(Row3(1L, names, listOf(Row2(1L, names))), Row3(2L, names, listOf(Row2(2L, names))))
      .inOrder()
  }

  @Test
  fun `a common table expression keeps its enclosing row in a nested list`() {
    val query = SELECT.COLUMNS(
      AUTHOR.ID,
      WITH(SELECT COLUMN BOOK.TITLE FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID)) { titles ->
        val written = SELECT COLUMN titles[BOOK.TITLE] FROM titles
        SELECT.DISTINCT(AUTHOR.NAME, written.asList()) FROM AUTHOR WHERE (AUTHOR.ID IS 2L)
      }.asList()
    ) FROM AUTHOR ORDER_BY AUTHOR.ID.ASC()

    assertThat(query.rowsIn(::library))
      .containsExactly(
        Row2(1L, listOf(Row2("Grace", listOf("Dune")))),
        Row2(2L, listOf(Row2("Grace", listOf("Emma")))),
        Row2(3L, listOf(Row2("Grace", listOf("Kernel"))))
      )
      .inOrder()
  }

  @Test
  fun `a list reads common table expressions that read each other`() {
    val shallow = books(shallow = true)
    val picked = (SELECT FROM AUTHOR WHERE (AUTHOR.ID LESS_THAN 3L) AS "picked").asCte()
    val copies = (SELECT FROM picked).asCte()
    val writers = (SELECT FROM copies).asCte()
    val query = WITH(picked, copies, writers) {
      val pickedIds = SELECT COLUMN picked[AUTHOR.ID] FROM picked WHERE (picked[AUTHOR.ID] IS BOOK.AUTHOR)
      val entities = SELECT FROM writers WHERE (writers[AUTHOR.ID] IN pickedIds)
      val sameName = WITH(SELECT FROM PUBLISHER WHERE (PUBLISHER.ID IS 1L) AS "Picked") { publishers ->
        (SELECT.COLUMNS(publishers[PUBLISHER.NAME], writers[AUTHOR.NAME]) FROM publishers CROSS_JOIN writers
            WHERE (writers[AUTHOR.ID] IS BOOK.AUTHOR))
      }
      val everyone = SELECT FROM copies ORDER_BY copies[AUTHOR.ID].ASC()
      val nested = SELECT.COLUMNS(picked[AUTHOR.ID], everyone.asList()) FROM picked WHERE
          (picked[AUTHOR.ID] IS BOOK.AUTHOR)
      SELECT.COLUMNS(BOOK.ID, entities.asList(), sameName.asList(), nested.asList()) FROM BOOK ORDER_BY BOOK.ID.ASC()
    }
    val everyone = listOf(shallow[0].author, shallow[1].author)

    assertThat(query.rowsIn(::library))
      .containsExactly(
        Row4(1L, listOf(shallow[0].author), listOf(Row2("Tor", "Ada")), listOf(Row2(1L, everyone))),
        Row4(2L, listOf(shallow[1].author), listOf(Row2("Tor", "Grace")), listOf(Row2(2L, everyone))),
        Row4(3L, emptyList<Any>(), emptyList<Any>(), emptyList<Any>())
      )
      .inOrder()
  }

  @Test
  fun `SQLite reports a common table expression that no enclosing query declares`() {
    val undeclared = (SELECT FROM AUTHOR).asCte()
    val query = WITH(SELECT FROM BOOK) { books ->
      SELECT.COLUMNS(books[BOOK.ID], (SELECT COLUMN undeclared[AUTHOR.ID] FROM undeclared).asList()) FROM books
    }

    library().use { database ->
      assertThat(sqliteErrorMessage { query.rows(database) }).startsWith("no such table: cte")
    }
  }

  @Test
  fun `distinct rows need the columns that their lists read`() {
    val titles = (SELECT COLUMN BOOK.TITLE FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID)).asList()

    assertThat((SELECT.DISTINCT(AUTHOR.ID, titles) FROM AUTHOR ORDER_BY AUTHOR.ID.ASC()).rowsIn(::library))
      .containsExactly(Row2(1L, listOf("Dune")), Row2(2L, listOf("Emma")), Row2(3L, listOf("Kernel")))
      .inOrder()
    assertThat(
      assertThrows(IllegalArgumentException::class.java) {
        (SELECT.DISTINCT(AUTHOR.NAME, titles) FROM AUTHOR).compile()
      }
    )
      .hasMessageThat()
      .isEqualTo(
        """A list of a SELECT DISTINCT uses "author"."id", which is not selected; select it, since it decides """ +
            "which rows are distinct"
      )
  }

  @Test
  fun `queries whose rows other SQL reads cannot select a list`() {
    val ids = (SELECT COLUMN BOOK.ID FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID)).asList()
    val listed = SELECT.COLUMNS(AUTHOR.NAME, ids) FROM AUTHOR
    val cases = listOf<Triple<String, () -> Any?, String>>(
      Triple(
        first = "a derived source",
        second = { listed AS "listed" },
        third = "Derived source listed cannot select a list; select the list in the outermost query"
      ),
      Triple(
        first = "a common table expression",
        second = { listed.asCte() },
        third = "A CTE cannot select a list; select the list in the outermost query"
      ),
      Triple(
        first = "a compound arm",
        second = { listed UNION_ALL listed },
        third = "A compound arm cannot select a list; select the list in a query of the compound's rows"
      ),
      Triple(
        first = "a partial model",
        second = { listed.mapTo(AUTHOR) },
        third = "mapTo(author) reads plain fields, but selected value 2 is a list"
      ),
      Triple(
        first = "an INSERT",
        second = { INSERT.INTO(AUTHOR).COLUMNS(columns = arrayOf(AUTHOR.NAME, AUTHOR.PUBLISHER)).SELECT(listed) },
        third = "INSERT … SELECT takes one value per column, but selected value 2 is a list"
      ),
      Triple(
        first = "a view",
        second = {
          compileViewDefinition(
            query = listed,
            viewName = "listed",
            columns = listOf("name", "ids"),
            blocks = emptyList()
          )
        },
        third = "Cannot create view 'listed': its definition cannot select a list; select the list in the outermost " +
            "query"
      ),
      Triple(
        first = "a query with a connection",
        second = { library().use { (SELECT FROM BOOK).usingConnection(it.connection).asList() } },
        third = "A nested query cannot use a connection; choose it on the outermost query"
      )
    )

    for ((label, use, message) in cases) {
      assertWithMessage(label)
        .that(assertThrows(IllegalArgumentException::class.java) { use() })
        .hasMessageThat()
        .isEqualTo(message)
    }
  }

  @Test
  fun `queries that only look for rows ignore their lists`() {
    val ids = (SELECT COLUMN BOOK.ID FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID)).asList()
    val authors = SELECT.COLUMNS(outputs = arrayOf(ids)) FROM AUTHOR WHERE (AUTHOR.PUBLISHER IS PUBLISHER.ID)

    assertThat((SELECT COLUMN PUBLISHER.ID FROM PUBLISHER WHERE EXISTS(authors)).rowsIn(::library))
      .containsExactly(1L, 2L)
  }

  @Test
  fun `the tables of lists are observed`() {
    val titles = (SELECT FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID)).asList()
    val authors = (SELECT.COLUMNS(AUTHOR.NAME, titles) FROM AUTHOR WHERE (AUTHOR.PUBLISHER IS PUBLISHER.ID)).asList()

    assertThat((SELECT.COLUMNS(PUBLISHER.NAME, authors) FROM PUBLISHER).observedTables())
      .containsExactly("publisher", "author", "book")
  }

  @Test
  fun `one statement loads the lists of several rows where each execution is expensive`() {
    val connection = testDbConnection(
      database = listsSchema(authorCount = 35),
      driver = driver
    )
    val books = (SELECT COLUMN BOOK.TITLE FROM BOOK WHERE ((BOOK.AUTHOR IS AUTHOR.ID) AND (BOOK.TITLE IS_NOT "x")))
    val authors = SELECT.COLUMNS(AUTHOR.ID, books.asList()) FROM AUTHOR
    val rowSql = """SELECT "author"."id" FROM "main"."author""""
    val listSql = """SELECT "book"."title" FROM "main"."book" WHERE ("book"."author" = ?) AND ("book"."title" != ?)"""
    val listsSql = List(16) { "SELECT *, $it FROM ($listSql LIMIT -1) WHERE ?" }.joinToString(separator = " UNION ALL ")
    val limitedSql = List(16) { "SELECT *, $it FROM ($listSql LIMIT 1) WHERE ?" }
      .joinToString(separator = " UNION ALL ")

    fun loads(rows: Int, combined: String, single: String) = List(listStatements(rows)) {
      when (kind) {
        DriverKind.SEPARATE_ROWS -> single
        else -> combined
      }
    }

    val cases = listOf<Triple<String, SelectQuery<*, *>, List<String>>>(
      Triple(
        first = "many rows",
        second = authors,
        third = loads(
          rows = 35,
          combined = listsSql,
          single = listSql
        ) + rowSql
      ),
      Triple(
        first = "one row",
        second = authors WHERE (AUTHOR.ID IS 3L),
        third = listOf(listSql, """$rowSql WHERE "author"."id" = ?""")
      ),
      Triple(
        first = "no rows",
        second = authors WHERE (AUTHOR.ID IS 99L),
        third = listOf("""$rowSql WHERE "author"."id" = ?""")
      ),
      Triple(
        first = "a limited list",
        second = SELECT.COLUMNS(AUTHOR.ID, (books LIMIT 1).asList()) FROM AUTHOR WHERE (AUTHOR.ID LESS_THAN 5L),
        third = loads(
          rows = 4,
          combined = limitedSql,
          single = "$listSql LIMIT 1"
        ) + """$rowSql WHERE "author"."id" < ?"""
      )
    )

    for ((label, query, sql) in cases) {
      executed.clear()
      query
        .usingConnection(connection)
        .execute()

      assertWithMessage(label)
        .that(executed)
        .isEqualTo(sql)
    }
    connection.pool.close()
  }

  @Test
  fun `lists come from the same state of the database as their rows`() {
    val connection = testDbConnection(
      database = listsSchema(authorCount = 40),
      driver = driver,
      fileName = folder.databasePath()
    )
    val titles = (SELECT COLUMN BOOK.TITLE FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID)).asList()
    val query = (SELECT.COLUMNS(AUTHOR.ID, titles) FROM AUTHOR ORDER_BY AUTHOR.ID.ASC()).usingConnection(connection)
    val expected = (1L..40L).map { Row2(it, listOf("title $it")) }

    val writer = thread(start = false) { connection.write { it.connection.execSQL("DELETE FROM book") } }

    val rows = query.useRows { rows ->
      rows
        .onEach { row ->
          if (row.first == 1L) {
            writer.start()
            writer.awaitBlockedOrDone()
          }
        }
        .toList()
    }
    writer.join()
    val later = query.execute()

    assertThat(rows).isEqualTo(expected)
    assertThat(later).isEqualTo(expected.map { Row2(it.first, emptyList<String>()) })
    connection.write { it.connection.execSQL("DELETE FROM author") }
    assertThat(query.execute()).isEmpty()
    connection.pool.close()
  }

  private fun listStatements(rows: Int) = when (kind) {
    DriverKind.SEPARATE_ROWS -> rows
    else -> (rows + 15) / 16
  }

  private fun listsSchema(authorCount: Int) = TestGeneratedDatabase(
    tableCount = 2,
    schema = listOf(
      "CREATE TABLE author (id INTEGER PRIMARY KEY, name TEXT NOT NULL, publisher INTEGER)",
      "CREATE TABLE book (id INTEGER PRIMARY KEY, title TEXT NOT NULL, author INTEGER NOT NULL)",
      "WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM n WHERE x < $authorCount) " +
          "INSERT INTO author SELECT x, 'author ' || x, NULL FROM n",
      "INSERT INTO book SELECT id, 'title ' || id, id FROM author"
    )
  )

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun kinds() = DriverKind.entries
  }
}

internal enum class DriverKind {
  SEPARATE_ROWS,
  CURSOR_WINDOWS,
  OWN_CONNECTION_POOL
}

internal class RecordingDriver(
  private val executed: MutableList<String>,
  private val kind: DriverKind
) : SQLiteDriver {
  private val driver = BundledSQLiteDriver()

  override val hasConnectionPool get() = kind == DriverKind.OWN_CONNECTION_POOL

  override fun open(fileName: String): SQLiteConnection = driver.open(fileName).let { connection ->
    object : SQLiteConnection by connection {
      override fun prepare(sql: String) = when {
        kind == DriverKind.CURSOR_WINDOWS -> WindowedStatement(
          sql = sql,
          statement = connection.prepare(sql),
          executed = executed
        )
        else -> RecordedStatement(
          sql = sql,
          statement = connection.prepare(sql),
          executed = executed
        )
      }
    }
  }
}

private open class RecordedStatement(
  private val sql: String,
  private val statement: SQLiteStatement,
  private val executed: MutableList<String>
) : SQLiteStatement by statement {
  override fun clearBindings() {
    executed += sql
    statement.clearBindings()
  }
}

private class WindowedStatement(
  sql: String,
  private val statement: SQLiteStatement,
  executed: MutableList<String>
) : RecordedStatement(
  sql = sql,
  statement = statement,
  executed = executed
), CursorWindowReads {
  override val rowCount = 1

  override fun getTextOrNull(index: Int) = when {
    statement.isNull(index) -> null
    else -> statement.getText(index)
  }

  override fun getBlobOrNull(index: Int) = when {
    statement.isNull(index) -> null
    else -> statement.getBlob(index)
  }

  override fun queryLong() = statement.queryLong()
}
