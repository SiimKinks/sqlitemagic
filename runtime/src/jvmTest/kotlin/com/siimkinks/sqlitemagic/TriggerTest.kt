package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_IGNORE
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_REPLACE
import com.siimkinks.sqlitemagic.connection.ConnectionOptions
import com.siimkinks.sqlitemagic.connection.PooledConnection
import com.siimkinks.sqlitemagic.connection.databasePath
import com.siimkinks.sqlitemagic.entity.EntityInsertResult
import com.siimkinks.sqlitemagic.entity.EntityPersistResult
import com.siimkinks.sqlitemagic.exception.OperationFailedException
import com.siimkinks.sqlitemagic.internal.GeneratedView
import com.siimkinks.sqlitemagic.internal.MutableScatterSet
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal class TriggerTest {
  @get:Rule
  val folder = TemporaryFolder()

  @Test
  fun `definitions render SQLite triggers`() {
    val recent = BOOK AS "recent"
    listOf(
      TRIGGER("log_title") AFTER UPDATE OF BOOK.TITLE ON BOOK WHEN {
        NEW.TITLE IS_NOT OLD.TITLE
      } BEGIN {
        INSERT
          .INTO(AUTHOR)
          .COLUMNS(AUTHOR.ID, AUTHOR.NAME)
          .VALUES(NEW.ID, OLD.TITLE)
      } to """CREATE TRIGGER "log_title" /* sqlitemagic */ AFTER UPDATE OF "title" ON "book" """ +
          """WHEN "new"."title" != "old"."title" BEGIN """ +
          """INSERT INTO "author" ("id", "name") VALUES ("new"."id", "old"."title"); END""",
      (TRIGGER("move") BEFORE UPDATE).OF(BOOK.TITLE, BOOK.AUTHOR) ON BOOK BEGIN {
        listOf(
          UPDATE OR CONFLICT_IGNORE TABLE AUTHOR SET (AUTHOR.NAME to "it's") WHERE (AUTHOR.ID IS OLD.AUTHOR),
          DELETE FROM AUTHOR WHERE (AUTHOR.ID IS NEW.AUTHOR)
        )
      } to """CREATE TRIGGER "move" /* sqlitemagic */ BEFORE UPDATE OF "title", "author" ON "book" BEGIN """ +
          """UPDATE OR IGNORE "author" SET "name" = 'it''s' WHERE "author"."id" = "old"."author"; """ +
          """DELETE FROM "author" WHERE "author"."id" = "new"."author"; END""",
      TRIGGER("""a "quoted" name""") AFTER INSERT ON BOOK BEGIN {
        INSERT
          .INTO(AUTHOR)
          .COLUMNS(AUTHOR.NAME)
          .SELECT(SELECT COLUMN recent.TITLE FROM recent WHERE (recent.ID IS NEW.ID))
      } to """CREATE TRIGGER "a ""quoted"" name" /* sqlitemagic */ AFTER INSERT ON "book" BEGIN """ +
          """INSERT INTO "author" ("name") SELECT "recent"."title" FROM "main"."book" AS "recent" """ +
          """WHERE "recent"."id" = "new"."id"; END""",
      TRIGGER("upsert") AFTER DELETE ON BOOK BEGIN {
        (INSERT INTO AUTHOR COLUMNS AUTHOR.ID VALUES OLD.AUTHOR ON_CONFLICT AUTHOR.ID).DO_UPDATE SET
            (AUTHOR.NAME to OLD.TITLE)
      } to """CREATE TRIGGER "upsert" /* sqlitemagic */ AFTER DELETE ON "book" BEGIN """ +
          """INSERT INTO "author" ("id") VALUES ("old"."author") ON CONFLICT ("id") DO UPDATE SET """ +
          """"name" = "old"."title"; END""",
      TRIGGER("guard") BEFORE DELETE ON BOOK BEGIN {
        listOf(RAISE(ABORT, "it's kept"), RAISE(FAIL, "f"), RAISE(ROLLBACK, "r"), RAISE(IGNORE))
      } to """CREATE TRIGGER "guard" /* sqlitemagic */ BEFORE DELETE ON "book" BEGIN """ +
          """SELECT RAISE(ABORT, 'it''s kept'); SELECT RAISE(FAIL, 'f'); SELECT RAISE(ROLLBACK, 'r'); """ +
          "SELECT RAISE(IGNORE); END",
      TRIGGER("raw") INSTEAD_OF INSERT ON BOOK BEGIN {
        INSERT RAW "INSERT INTO author (name) VALUES (new.title)"
      } to """CREATE TRIGGER "raw" /* sqlitemagic */ INSTEAD OF INSERT ON "book" BEGIN """ +
          "INSERT INTO author (name) VALUES (new.title); END"
    ).forEach { (definition, sql) ->
      assertWithMessage(definition.toString())
        .that(definition.compile().sql)
        .isEqualTo(sql)
    }
  }

  @Test
  fun `definitions that cannot be stored name their trigger`() {
    val name = AUTHOR.NAME.asParameter("name")
    listOf(
      TRIGGER("bound") AFTER INSERT ON BOOK BEGIN { UPDATE TABLE AUTHOR SET (AUTHOR.NAME to name) } to
          "Cannot create trigger 'bound': its definition cannot take parameter 'name'",
      TRIGGER("foreign") AFTER INSERT ON BOOK BEGIN { DELETE FROM AUTHOR WHERE (AUTHOR.ID IS BOOK.ID) } to
          "A field requires the exact table occurrence of its FROM, UPDATE, DELETE or INSERT"
    ).forEach { (definition, message) ->
      val failure = assertThrows(IllegalStateException::class.java) { definition.compile() }

      assertWithMessage(definition.toString())
        .that(failure.message to failure.cause?.message)
        .isEqualTo("Error creating trigger ${definition.compiledName()}" to message)
    }
    assertThrows(IllegalArgumentException::class.java) { TRIGGER("aliased") AFTER INSERT ON (BOOK AS "b") }
  }

  @Test
  fun `triggers of one event run in the registered order`() {
    val first = noting("first")
    val second = noting("second")
    listOf(
      listOf(first, second) to listOf("first", "second"),
      listOf(second, first) to listOf("second", "first")
    ).forEach { (triggers, expected) ->
      library(triggers).use { database ->
        database.addBook()

        assertThat(database.notes()).isEqualTo(expected)
      }
    }
  }

  @Test
  fun `opening a database stores exactly the registered triggers`() {
    val path = folder.databasePath()
    fun open(vararg triggers: TriggerDefinition) = fileLibrary(
      path = path,
      triggers = triggers.asList()
    )
    open(noting("kept"), noting("edited"), noting("removed")).use { connection ->
      connection.write { it.connection.execSQL("CREATE TRIGGER own AFTER INSERT ON book BEGIN SELECT 1; END") }
    }
    val edited = TRIGGER("edited") AFTER DELETE ON BOOK BEGIN { INSERT INTO AUTHOR COLUMNS AUTHOR.NAME VALUES "x" }

    listOf(
      listOf(noting("added"), noting("kept"), edited) to listOf("own", "edited", "kept", "added"),
      listOf(noting("kept"), noting("added"), edited) to listOf("own", "edited", "added", "kept"),
      emptyList<TriggerDefinition>() to listOf("own")
    ).forEach { (triggers, expected) ->
      open(*triggers.toTypedArray()).use { connection -> assertThat(connection.triggerNames()).isEqualTo(expected) }
    }
  }

  @Test
  fun `opening an unchanged database writes nothing`() {
    val path = folder.databasePath()
    fun open() = fileLibrary(
      path = path,
      triggers = listOf(noting("first"), noting("second")),
      schema = LIBRARY + SEARCH
    ).use { connection ->
      connection.write { pooled -> pooled.connection.query("PRAGMA schema_version") { it.getLong(0) }.single() }
    }

    assertThat(open()).isEqualTo(open())
  }

  @Test
  fun `a trigger that cannot be created fails the open and names itself`() {
    val failure = assertThrows(IllegalStateException::class.java) {
      library(listOf(noting("twice"), noting("twice"))).use(TestDatabase::addBook)
    }

    assertThat(failure).hasMessageThat().isEqualTo("Error creating trigger twice")
    assertThat(failure).hasCauseThat().hasMessageThat().contains("already exists")
  }

  @Test
  fun `a full-text index follows a trigger that rewrites its row`() {
    val rewrite = TRIGGER("rewrite") AFTER UPDATE OF BOOK.TITLE ON BOOK WHEN { NEW.TITLE IS "beta" } BEGIN {
      UPDATE TABLE BOOK SET (BOOK.TITLE to "gamma") WHERE (BOOK.ID IS NEW.ID)
    }
    listOf(
      "created with the index" to LIBRARY + SEARCH,
      "registered before the index exists" to LIBRARY
    ).forEach { (label, schema) ->
      val path = folder.databasePath("$label.db")
      fileLibrary(
        path = path,
        triggers = listOf(rewrite),
        schema = schema
      ).use { connection ->
        if (schema == LIBRARY) {
          connection.write { pooled -> SEARCH.forEach(pooled.connection::execSQL) }
        }
        connection.write { it.connection.execSQL("INSERT INTO book VALUES (7, 'alpha', 1)") }
      }
      fileLibrary(
        path = path,
        triggers = listOf(rewrite),
        schema = schema
      ).use { connection ->
        connection.write { it.connection.execSQL("UPDATE book SET title = 'beta'") }

        assertWithMessage(label)
          .that(
            listOf("alpha", "beta", "gamma").associateWith { word ->
              connection.write { pooled ->
                pooled.connection.query("SELECT rowid FROM book_fts WHERE book_fts MATCH '$word'") { it.getLong(0) }
              }
            }
          )
          .isEqualTo(mapOf("alpha" to emptyList(), "beta" to emptyList(), "gamma" to listOf(7L)))
        connection.write { it.connection.execSQL("INSERT INTO book_fts(book_fts, rank) VALUES ('integrity-check', 1)") }
      }
    }
  }

  @Test
  fun `RAISE rejects or skips the change`() {
    fun guard(raise: TriggerRows.() -> TriggerStatement) = listOf(
      TRIGGER("guard") BEFORE UPDATE ON BOOK WHEN { OLD.ID IS 2L } BEGIN { raise() }
    )

    library(guard { RAISE(ABORT, "Emma is final") }).use { database ->
      val message = sqliteErrorMessage { database.renameBooks() }

      assertThat(message).contains("Emma is final")
      assertThat(database.titles()).isEqualTo(listOf("Dune", "Emma"))
    }
    library(guard { RAISE(IGNORE) }).use { database ->
      assertThat(database.renameBooks()).isEqualTo(1)
      assertThat(database.titles()).isEqualTo(listOf("New", "Emma"))
    }
  }

  @Test
  fun `a trigger makes a view writable and the write notifies`() {
    val trigger = TRIGGER("write") INSTEAD_OF INSERT ON AUTHOR_SUMMARY BEGIN {
      INSERT INTO AUTHOR COLUMNS AUTHOR.NAME VALUES NEW.NAME
    }
    TestDatabase(
      *LIBRARY.toTypedArray(),
      "CREATE VIEW author_summary AS SELECT name FROM author",
      triggers = listOf(trigger)
    ).use { database ->
      val recorder = database.connection.recordTriggers()

      val counts = listOf(
        (INSERT INTO AUTHOR_SUMMARY COLUMNS AUTHOR_SUMMARY.NAME VALUES "Ada")
          .usingConnection(database.connection)
          .execute(),
        (INSERT RAW "INSERT INTO author_summary (name) VALUES ('Eve')")
          .notifies(AUTHOR_SUMMARY)
          .usingConnection(database.connection)
          .execute()
      )

      assertThat(Triple(counts, database.notes(), recorder.triggers))
        .isEqualTo(Triple(listOf(0, 0), listOf("Ada", "Eve"), List(2) { setOf("author_summary", "author") }))
    }
  }

  @Test
  fun `triggers of a view return when a debug database recreates it`() {
    val trigger = TRIGGER("write") INSTEAD_OF INSERT ON AUTHOR_SUMMARY BEGIN {
      INSERT INTO AUTHOR COLUMNS AUTHOR.NAME VALUES NEW.NAME
    }
    val path = folder.databasePath()
    fun open(summary: SelectQuery<*, *>) = OpenLibrary(
      testDbConnection(
        database = object : GeneratedDatabase by TestGeneratedDatabase(
          tableCount = 1,
          schema = LIBRARY + "CREATE VIEW author_summary AS SELECT 'stale' AS name"
        ) {
          override val isDebug = true

          override fun collectGeneratedViews(views: MutableList<GeneratedView>) {
            views += GeneratedView(
              viewName = "author_summary",
              temporary = false,
              query = { summary },
              columns = listOf("name")
            )
          }
        },
        fileName = path,
        triggers = RegisteredTriggers(listOf(trigger))
      )
    )

    listOf(
      SELECT COLUMN AUTHOR.NAME FROM AUTHOR,
      SELECT COLUMN AUTHOR.NAME FROM AUTHOR WHERE (AUTHOR.NAME IS "Ada")
    ).forEach { summary ->
      open(summary).use { assertThat(it.triggerNames()).containsExactly("write") }
    }
  }

  @Test
  fun `triggers do not run during upgrades and return after them`() {
    val path = folder.databasePath()
    fun open(version: Int, trigger: TriggerDefinition) = fileLibrary(
      path = path,
      triggers = listOf(trigger),
      version = version
    )
    val broken = TRIGGER("note") AFTER INSERT ON BOOK BEGIN { INSERT.INTO(AUTHOR).DEFAULT_VALUES() }
    open(version = 1, trigger = noting("note")).use(OpenLibrary::triggerNames)

    assertThrows(IllegalStateException::class.java) {
      open(version = 2, trigger = broken).use(OpenLibrary::triggerNames)
    }
    val versionAfterFailure = BundledSQLiteDriver()
      .open(path)
      .use { connection -> connection.query("PRAGMA user_version") { it.getLong(0) }.single() }
    val upgraded = open(version = 2, trigger = noting("note")).use { connection ->
      connection.write { pooled ->
        pooled.connection.query("SELECT (SELECT count(*) FROM book), (SELECT count(*) FROM author)") {
          it.getLong(0) to it.getLong(1)
        }
      } to connection.triggerNames()
    }

    assertThat(versionAfterFailure to upgraded).isEqualTo(1L to (listOf(3L to 0L) to listOf("note")))
  }

  @Test
  fun `clearing data runs no triggers and keeps them`() {
    val database = object : GeneratedDatabase by TestGeneratedDatabase(tableCount = 1, schema = LIBRARY) {
      override fun clearData(connection: SQLiteConnection) = MutableScatterSet<String>().also { changedTables ->
        connection.execSQL("DELETE FROM author")
        connection.execSQL("DELETE FROM book")
        changedTables += "book"
      }
    }
    val deleted = TRIGGER("deleted") AFTER DELETE ON BOOK BEGIN {
      INSERT INTO AUTHOR COLUMNS AUTHOR.NAME VALUES OLD.TITLE
    }
    OpenLibrary(
      testDbConnection(
        database = database,
        triggers = RegisteredTriggers(listOf(deleted, noting("inserted")))
      )
    ).use { library ->
      library.clearData()

      val authors = library.write { pooled ->
        pooled.connection.query("SELECT count(*) FROM author") { it.getLong(0) }
      }
      assertThat(authors to library.triggerNames()).isEqualTo(listOf(0L) to listOf("inserted", "deleted"))
    }
  }

  @Test
  fun `clearing data runs no triggers of temporary tables and keeps them`() {
    val generated = TestGeneratedDatabase(
      tableCount = 1,
      schema = LIBRARY,
      temporarySchema = listOf("CREATE TEMP TABLE visit (id INTEGER PRIMARY KEY)", "INSERT INTO visit VALUES (1)")
    )
    val database = object : GeneratedDatabase by generated {
      override fun clearData(connection: SQLiteConnection) = MutableScatterSet<String>().also {
        connection.execSQL("DELETE FROM visit")
      }
    }
    val left = TRIGGER("left") AFTER DELETE ON TEMPORARY_VISIT BEGIN {
      INSERT INTO AUTHOR COLUMNS AUTHOR.NAME VALUES "left"
    }
    OpenLibrary(
      testDbConnection(
        database = database,
        triggers = RegisteredTriggers(listOf(left))
      )
    ).use { library ->
      library.clearData()

      val authorsAndTriggers = library.write { pooled ->
        pooled.connection.query(
          "SELECT (SELECT count(*) FROM author), (SELECT count(*) FROM sqlite_temp_master WHERE type = 'trigger')"
        ) { it.getLong(0) to it.getLong(1) }
      }
      assertThat(authorsAndTriggers).isEqualTo(listOf(0L to 1L))
    }
  }

  @Test
  fun `triggers do not run during downgrades and return after them`() {
    val path = folder.databasePath()
    fun open(version: Int) = OpenLibrary(
      testDbConnection(
        database = TestGeneratedDatabase(
          tableCount = 1,
          schema = LIBRARY,
          dbVersion = version
        ),
        fileName = path,
        triggers = RegisteredTriggers(listOf(noting("note"))),
        downgrader = { connection, _, _ -> connection.execSQL("INSERT INTO book VALUES (3, 'Fixed', 1)") }
      )
    )
    open(version = 2).use(OpenLibrary::triggerNames)

    val downgraded = open(version = 1).use { library ->
      library.write { pooled ->
        pooled.connection.query("SELECT (SELECT count(*) FROM book), (SELECT count(*) FROM author)") {
          it.getLong(0) to it.getLong(1)
        }
      } to library.triggerNames()
    }

    assertThat(downgraded).isEqualTo(listOf(3L to 0L) to listOf("note"))
  }

  @Test
  fun `registered triggers turn on recursive triggers before the connection is configured`() {
    listOf<Triple<String, ((SQLiteConnection) -> Unit)?, Long>>(
      Triple("default", null, 1L),
      Triple("turned off", { it.execSQL("PRAGMA recursive_triggers = OFF") }, 0L)
    ).forEach { (label, configure, expected) ->
      OpenLibrary(
        testDbConnection(
          database = TestGeneratedDatabase(
            tableCount = 1,
            schema = LIBRARY
          ),
          triggers = RegisteredTriggers(listOf(noting("note"))),
          options = ConnectionOptions(configureConnection = configure)
        )
      ).use { library ->
        assertWithMessage(label)
          .that(library.write { pooled -> pooled.connection.query("PRAGMA recursive_triggers") { it.getLong(0) } })
          .isEqualTo(listOf(expected))
      }
    }
  }

  @Test
  fun `a trigger of a temporary table is created each time the database opens`() {
    val path = folder.databasePath()
    val trigger = TRIGGER("visit") AFTER INSERT ON TEMPORARY_VISIT BEGIN {
      INSERT INTO AUTHOR COLUMNS AUTHOR.NAME VALUES "visited"
    }
    repeat(2) { opened ->
      OpenLibrary(
        testDbConnection(
          database = TestGeneratedDatabase(
            tableCount = 1,
            schema = LIBRARY,
            temporarySchema = listOf("CREATE TEMP TABLE visit (id INTEGER PRIMARY KEY)")
          ),
          fileName = path,
          triggers = RegisteredTriggers(listOf(trigger))
        )
      ).use { library ->
        val authors = library.write { pooled ->
          pooled.connection.execSQL("INSERT INTO visit VALUES (1)")
          pooled.connection.query("SELECT count(*) FROM author") { it.getLong(0) }.single()
        }

        assertThat(authors to library.triggerNames()).isEqualTo(opened + 1L to emptyList<String>())
      }
    }
  }

  @Test
  fun `writes notify the tables that triggers change`() {
    data class Case(
      val label: String,
      val triggers: List<TriggerDefinition>,
      val write: (DbConnection) -> Any?,
      val expected: Set<String>
    )

    val bookToAuthor = noting("book")
    val authorToPublisher = TRIGGER("author") AFTER INSERT ON AUTHOR BEGIN {
      UPDATE TABLE PUBLISHER SET (PUBLISHER.NAME to "x")
    }
    val deletedAuthor = TRIGGER("deleted") AFTER DELETE ON AUTHOR BEGIN {
      INSERT INTO PUBLISHER COLUMNS PUBLISHER.NAME VALUES "x"
    }
    val rawSeries = TRIGGER("raw") AFTER INSERT ON PUBLISHER BEGIN {
      (DELETE RAW "DELETE FROM series").notifies(SERIES)
    }
    val insertBook = INSERT.INTO(BOOK).COLUMNS(BOOK.TITLE, BOOK.AUTHOR).VALUES("New", 1L)
    listOf(
      Case(
        label = "insert through two triggers",
        triggers = listOf(bookToAuthor, authorToPublisher),
        write = { insertBook.usingConnection(it).execute() },
        expected = setOf("book", "author", "publisher")
      ),
      Case(
        label = "insert that runs no delete trigger",
        triggers = listOf(bookToAuthor, deletedAuthor),
        write = { insertBook.usingConnection(it).execute() },
        expected = setOf("book", "author")
      ),
      Case(
        label = "delete that runs no insert trigger",
        triggers = listOf(bookToAuthor),
        write = { (DELETE FROM BOOK).usingConnection(it).execute() },
        expected = setOf("book")
      ),
      Case(
        label = "delete that cascades to a table with a trigger",
        triggers = listOf(
          TRIGGER("cascaded") AFTER DELETE ON AUTHOR BEGIN { INSERT INTO SERIES COLUMNS SERIES.NAME VALUES "x" }
        ),
        write = { (DELETE FROM PUBLISHER).usingConnection(it).execute() },
        expected = setOf("publisher", "author", "series")
      ),
      Case(
        label = "replacement that turns a nested insert into one",
        triggers = listOf(bookToAuthor, deletedAuthor, rawSeries),
        write = {
          INSERT
            .OR(CONFLICT_REPLACE)
            .INTO(BOOK)
            .COLUMNS(BOOK.ID, BOOK.TITLE, BOOK.AUTHOR)
            .VALUES(9L, "New", 1L)
            .usingConnection(it)
            .execute()
        },
        expected = setOf("book", "author", "publisher", "series")
      ),
      Case(
        label = "raw statement",
        triggers = listOf(bookToAuthor),
        write = {
          (INSERT RAW "INSERT INTO book (title, author) VALUES ('New', 1)")
            .notifies(BOOK)
            .usingConnection(it)
            .execute()
        },
        expected = setOf("book", "author")
      ),
      Case(
        label = "raw statement in a trigger",
        triggers = listOf(rawSeries),
        write = { (INSERT INTO PUBLISHER COLUMNS PUBLISHER.NAME VALUES "x").usingConnection(it).execute() },
        expected = setOf("publisher", "series")
      )
    ).forEach { case ->
      library(case.triggers).use { database ->
        val recorder = database.connection.recordTriggers()

        case.write(database.connection)

        assertWithMessage(case.label)
          .that(recorder.triggers)
          .containsExactly(case.expected)
      }
    }
  }

  @Test
  fun `writes that report no rows notify the tables that triggers changed`() {
    data class Case(
      val label: String,
      val write: (DbConnection) -> Any?,
      val expected: List<Set<String>>
    )

    val books = TestSchema.table
    val adapter = TestAdapter()
    val stored = TestEntity()
    val skipped = TestEntity(
      id = "id-2",
      key = "skipped"
    )
    val triggers = listOf(
      TRIGGER("soft_delete") BEFORE DELETE ON books BEGIN {
        listOf(
          (UPDATE RAW "UPDATE books SET name = 'deleted' WHERE id = old.id").notifies(books),
          RAISE(IGNORE)
        )
      },
      TRIGGER("note") BEFORE INSERT ON books BEGIN { INSERT INTO AUTHOR COLUMNS AUTHOR.NAME VALUES "note" },
      TRIGGER("skip") BEFORE INSERT ON books WHEN {
        testStringKey(
          table = NEW,
          name = "key"
        ) IS "skipped"
      } BEGIN { RAISE(IGNORE) },
      TRIGGER("view") INSTEAD_OF DELETE ON AUTHOR_SUMMARY BEGIN {
        DELETE FROM AUTHOR WHERE (AUTHOR.NAME IS OLD.NAME)
      }
    )
    listOf(
      Case(
        label = "statement",
        write = {
          (DELETE FROM books)
            .usingConnection(it)
            .execute()
        },
        expected = listOf(setOf("books", "author"))
      ),
      Case(
        label = "raw statement",
        write = {
          (INSERT RAW "INSERT OR IGNORE INTO books VALUES ('id-1', 'other', 'name')")
            .notifies(books)
            .usingConnection(it)
            .execute()
        },
        expected = listOf(setOf("books", "author"))
      ),
      Case(
        label = "entity delete",
        write = {
          adapter
            .delete(stored)
            .usingConnection(it)
            .execute()
        },
        expected = listOf(setOf("books", "author"))
      ),
      Case(
        label = "entity insert that throws",
        write = {
          assertThrows(OperationFailedException::class.java) {
            adapter
              .insert(skipped)
              .usingConnection(it)
              .execute()
          }
        },
        expected = listOf(setOf("books", "author"))
      ),
      Case(
        label = "bulk insert that rolls back",
        write = {
          adapter
            .bulkInsert(listOf(skipped))
            .usingConnection(it)
            .execute()
        },
        expected = emptyList()
      ),
      Case(
        label = "bulk insert that keeps other rows",
        write = {
          adapter
            .bulkInsert(listOf(skipped, TestEntity(id = "id-3")))
            .conflictAlgorithm(CONFLICT_IGNORE)
            .usingConnection(it)
            .execute()
        },
        expected = listOf(setOf("books", "author"))
      ),
      Case(
        label = "bulk insert that rolls back in a committed transaction",
        write = {
          it.newTransaction().use { transaction ->
            adapter
              .bulkInsert(listOf(skipped))
              .usingConnection(it)
              .execute()
            transaction.markSuccessful()
          }
        },
        expected = emptyList()
      ),
      Case(
        label = "statement without matching rows",
        write = {
          (DELETE RAW "DELETE FROM books WHERE id = 'missing'")
            .notifies(books)
            .usingConnection(it)
            .execute()
        },
        expected = emptyList()
      ),
      Case(
        label = "view statement without matching rows",
        write = {
          (DELETE FROM AUTHOR_SUMMARY WHERE (AUTHOR_SUMMARY.NAME IS "missing"))
            .usingConnection(it)
            .execute()
        },
        expected = emptyList()
      )
    ).forEach { case ->
      TestDatabase(
        *LIBRARY.toTypedArray(),
        BOOKS,
        "INSERT INTO books VALUES ('id-1', 'key-1', 'name')",
        "CREATE VIEW author_summary AS SELECT name FROM author",
        triggers = triggers
      ).use { database ->
        val recorder = database.connection.recordTriggers()

        case.write(database.connection)

        assertWithMessage(case.label)
          .that(recorder.triggers)
          .isEqualTo(case.expected)
      }
    }
  }

  @Test
  fun `entity operations whose row a trigger skips`() {
    data class Case(
      val label: String,
      val write: (DbConnection) -> Any?,
      val result: Any?,
      val stored: List<String>
    )

    val adapter = TestAdapter()
    val guarded = TestEntity(name = "new")
    val skipped = TestEntity(id = "skipped")
    val other = TestEntity(id = "other")
    val books = TestSchema.table
    listOf(
      Case(
        label = "insert",
        write = {
          adapter
            .insert(skipped)
            .usingConnection(it)
            .execute()
        },
        result = OperationFailedException::class,
        stored = listOf("id-1:name")
      ),
      Case(
        label = "insert that ignores conflicts",
        write = {
          adapter
            .insert(skipped)
            .conflictAlgorithm(CONFLICT_IGNORE)
            .usingConnection(it)
            .execute()
        },
        result = EntityInsertResult.Ignored,
        stored = listOf("id-1:name")
      ),
      Case(
        label = "bulk insert",
        write = {
          adapter
            .bulkInsert(listOf(other, skipped))
            .usingConnection(it)
            .execute()
        },
        result = false,
        stored = listOf("id-1:name")
      ),
      Case(
        label = "bulk insert that ignores conflicts",
        write = {
          adapter
            .bulkInsert(listOf(other, skipped))
            .conflictAlgorithm(CONFLICT_IGNORE)
            .usingConnection(it)
            .execute()
        },
        result = true,
        stored = listOf("id-1:name", "other:name")
      ),
      Case(
        label = "update",
        write = {
          adapter
            .update(guarded)
            .usingConnection(it)
            .execute()
        },
        result = false,
        stored = listOf("id-1:name")
      ),
      Case(
        label = "persist",
        write = {
          adapter
            .persist(guarded)
            .usingConnection(it)
            .execute()
        },
        result = SQLiteException::class,
        stored = listOf("id-1:name")
      ),
      Case(
        label = "persist that replaces",
        write = {
          adapter
            .persist(guarded)
            .conflictAlgorithm(CONFLICT_REPLACE)
            .usingConnection(it)
            .execute()
        },
        result = EntityPersistResult.Inserted(2L),
        stored = listOf("id-1:new")
      )
    ).forEach { case ->
      TestDatabase(
        BOOKS,
        "INSERT INTO books VALUES ('id-1', 'key-1', 'name')",
        triggers = listOf(
          TRIGGER("skip_insert") BEFORE INSERT ON books WHEN {
            testStringKey(
              table = NEW,
              name = "id"
            ) IS "skipped"
          } BEGIN { RAISE(IGNORE) },
          TRIGGER("skip_update") BEFORE UPDATE ON books BEGIN { RAISE(IGNORE) }
        )
      ).use { database ->
        val result = try {
          case.write(database.connection)
        } catch (failure: Exception) {
          failure::class
        }

        assertWithMessage(case.label)
          .that(result to database.query("SELECT id || ':' || name FROM books ORDER BY id") { it.getText(0) })
          .isEqualTo(case.result to case.stored)
      }
    }
  }

  @Test
  fun `a rolled back transaction notifies nothing and a committed one once`() {
    library(listOf(noting("book"))).use { database ->
      val recorder = database.connection.recordTriggers()
      listOf(false, true).forEach { commits ->
        val transaction = database.connection.newTransaction()
        repeat(2) { database.addBook() }
        if (commits) {
          transaction.markSuccessful()
        }
        transaction.end()
      }

      assertThat(recorder.triggers).containsExactly(setOf("book", "author"))
      assertThat(database.notes()).isEqualTo(listOf("book", "book"))
    }
  }

  private fun noting(name: String) = TRIGGER(name) AFTER INSERT ON BOOK BEGIN {
    INSERT INTO AUTHOR COLUMNS AUTHOR.NAME VALUES name
  }

  private fun TriggerDefinition.compiledName() = toString().removeSurrounding(
    prefix = "TRIGGER(",
    suffix = ")"
  )

  private fun library(triggers: List<TriggerDefinition>) = TestDatabase(
    *LIBRARY.toTypedArray(),
    triggers = triggers,
    foreignKeys = listOf(
      cascadingForeignKey(
        table = "author",
        referencedTable = "publisher"
      )
    )
  )

  private fun fileLibrary(
    path: String,
    triggers: List<TriggerDefinition>,
    schema: List<String> = LIBRARY,
    version: Int = 1
  ) = OpenLibrary(
    testDbConnection(
      database = TestGeneratedDatabase(
        tableCount = 1,
        schema = schema,
        dbVersion = version
      ),
      fileName = path,
      triggers = RegisteredTriggers(triggers),
      resources = { "INSERT INTO book VALUES (3, 'Fixed', 1)".byteInputStream() }
    )
  )
}

private class OpenLibrary(private val connection: DbConnectionImpl) : AutoCloseable {
  fun <T> write(block: (PooledConnection) -> T) = connection.write(block)

  fun clearData() = connection.clearData()

  fun triggerNames() = write { pooled ->
    pooled.connection.query("SELECT name FROM sqlite_master WHERE type = 'trigger' ORDER BY rowid") { it.getText(0) }
  }

  override fun close() = connection.pool.close()
}

private fun TestDatabase.addBook() = INSERT
  .INTO(BOOK)
  .COLUMNS(BOOK.TITLE, BOOK.AUTHOR)
  .VALUES("New", 1L)
  .usingConnection(connection)
  .execute()

private fun TestDatabase.renameBooks() = (UPDATE TABLE BOOK SET (BOOK.TITLE to "New"))
  .usingConnection(connection)
  .execute()

private fun TestDatabase.notes() = query("SELECT name FROM author ORDER BY id") { it.getText(0) }

private fun TestDatabase.titles() = query("SELECT title FROM book ORDER BY id") { it.getText(0) }

private val TEMPORARY_VISIT = object : Table<Unit>(
  name = "visit",
  alias = null,
  temporary = true
) {}

private val LIBRARY = listOf(
  "CREATE TABLE publisher (id INTEGER PRIMARY KEY, name TEXT)",
  "CREATE TABLE author (id INTEGER PRIMARY KEY, name TEXT NOT NULL, publisher INTEGER)",
  "CREATE TABLE book (id INTEGER PRIMARY KEY, title TEXT NOT NULL, author INTEGER NOT NULL)",
  "CREATE TABLE series (id INTEGER PRIMARY KEY, name TEXT)",
  "INSERT INTO publisher VALUES (1, 'Tor')",
  "INSERT INTO book VALUES (1, 'Dune', 1), (2, 'Emma', 2)"
)

private const val BOOKS = "CREATE TABLE books (id TEXT PRIMARY KEY, key TEXT, name TEXT)"

private val SEARCH = listOf(
  "DELETE FROM book",
  "CREATE VIRTUAL TABLE book_fts USING fts5(title, content='book', content_rowid='id')",
  """CREATE TRIGGER "book_fts_ai" AFTER INSERT ON "book" BEGIN
    |INSERT INTO "book_fts"(rowid, "title") VALUES (new."id", new."title"); END""".trimMargin(),
  """CREATE TRIGGER "book_fts_au" AFTER UPDATE OF "id", "title" ON "book" WHEN old."title" IS NOT new."title" BEGIN
    |INSERT INTO "book_fts"("book_fts", rowid, "title") VALUES ('delete', old."id", old."title");
    |INSERT INTO "book_fts"(rowid, "title") VALUES (new."id", new."title"); END""".trimMargin()
)
