package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteException
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.entity.EntityReplaceAllResult
import com.siimkinks.sqlitemagic.exception.OperationFailedException
import com.siimkinks.sqlitemagic.internal.EntityDefaultIdentityAdapter
import com.siimkinks.sqlitemagic.internal.EntityGeneratedIdAdapter
import com.siimkinks.sqlitemagic.internal.GeneratedForeignKey
import com.siimkinks.sqlitemagic.internal.ReplaceAllBuilder
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import kotlin.coroutines.cancellation.CancellationException

@RunWith(Parameterized::class)
internal class ReplaceAllTest(private val kind: DriverKind) {
  private val statements = mutableListOf<String>()

  @Test
  fun `writes only the rows that differ and reports each kind of change`() = library { database ->
    database.execSQL(
      """
        CREATE TRIGGER log_update AFTER UPDATE ON book BEGIN
          INSERT INTO log VALUES ('update ' || new.id);
        END
      """
    )
    val triggers = database.connection.recordTriggers()

    val result = database
      .replaceBooks(DUNE, EMMA.copy(title = "Emma, revised"), ULYSSES)
      .execute()

    assertThat(result).isEqualTo(
      EntityReplaceAllResult(
        inserted = 1,
        updated = 1,
        deleted = 1,
        unchanged = 1
      )
    )
    assertThat(database.strings("SELECT id || ' ' || title || ' ' || author FROM book ORDER BY id"))
      .containsExactly("1 Dune 1", "2 Emma, revised 1", "4 Ulysses 1")
      .inOrder()
    assertThat(database.strings("SELECT entry FROM log")).containsExactly("update 2")
    assertThat(triggers.triggers).containsExactly(setOf("book"))
  }

  @Test
  fun `a list that matches the table writes and notifies nothing`() = library { database ->
    val triggers = database.connection.recordTriggers()
    val changes = database.strings("SELECT total_changes()")

    val result = database
      .replaceBooks(DUNE, EMMA, IVANHOE)
      .execute()

    assertThat(result).isEqualTo(
      EntityReplaceAllResult(
        inserted = 0,
        updated = 0,
        deleted = 0,
        unchanged = 3
      )
    )
    assertThat(database.strings("SELECT total_changes()")).isEqualTo(changes)
    assertThat(triggers.triggers).isEmpty()
  }

  @Test
  fun `where limits the deletion but not the writes`() = library { database ->
    val result = database
      .replaceBooks(DUNE, IVANHOE.copy(author = ADA))
      .where(BOOK.AUTHOR IS ADA.id)
      .execute()

    assertThat(result).isEqualTo(
      EntityReplaceAllResult(
        inserted = 0,
        updated = 1,
        deleted = 1,
        unchanged = 1
      )
    )
    assertThat(database.strings("SELECT id || ' ' || author FROM book ORDER BY id"))
      .containsExactly("1 1", "3 1")
      .inOrder()
  }

  @Test
  fun `an empty list deletes the rows in scope`() = library { database ->
    val triggers = database.connection.recordTriggers()

    val inScope = database
      .replaceBooks()
      .where(BOOK.AUTHOR IS ADA.id)
      .execute()
    val remaining = database.strings("SELECT title FROM book")
    val all = database
      .replaceBooks()
      .execute()

    assertThat(listOf(inScope.deleted, all.deleted))
      .containsExactly(2, 1)
      .inOrder()
    assertThat(remaining).containsExactly("Ivanhoe")
    assertThat(triggers.triggers).containsExactly(setOf("book"), setOf("book"))
  }

  @Test
  fun `related objects are written only when they differ and only their table is notified`() = library { database ->
    val triggers = database.connection.recordTriggers()
    val renamed = ADA.copy(name = "Ada Lovelace")

    val result = database
      .replaceBooks(DUNE.copy(author = renamed), EMMA.copy(author = renamed), IVANHOE)
      .execute()

    assertThat(result).isEqualTo(
      EntityReplaceAllResult(
        inserted = 0,
        updated = 0,
        deleted = 0,
        unchanged = 3
      )
    )
    assertThat(database.strings("SELECT name FROM author ORDER BY id"))
      .containsExactly("Ada Lovelace", "Walter")
      .inOrder()
    assertThat(triggers.triggers).containsExactly(setOf("author"))
  }

  @Test
  fun `a unique column identifies the rows and an existing row keeps its ID`() = library { database ->
    val result = database
      .replaceAll(
        adapter = AUTHOR_ADAPTER,
        table = AUTHOR,
        entities = listOf(
          ADA.copy(id = 7),
          Author(
            id = 9,
            name = "Jane",
            publisher = null
          )
        )
      )
      .byColumn(
        testStringKey(
          table = AUTHOR,
          name = "name"
        )
      )
      .execute()

    assertThat(result).isEqualTo(
      EntityReplaceAllResult(
        inserted = 1,
        updated = 0,
        deleted = 1,
        unchanged = 1
      )
    )
    assertThat(database.strings("SELECT id || ' ' || name FROM author ORDER BY id"))
      .containsExactly("1 Ada", "9 Jane")
      .inOrder()
  }

  @Test
  fun `ignored null values are kept and are no difference`() = values { database ->
    val stored = Value(
      id = "a",
      text = "text",
      real = 1.5
    )
    database
      .replaceValues(stored)
      .execute()

    val withoutText = stored.copy(text = null)
    val results = listOf(withoutText, Value(id = "a"), withoutText.copy(real = 2.5)).map {
      database
        .replaceValues(it)
        .ignoreNullValues()
        .execute()
        .updated
    }

    val withNewRow = database
      .replaceValues(
        Value(id = "a"),
        Value(
          id = "b",
          text = "new"
        )
      )
      .ignoreNullValues()
      .execute()

    assertThat(results)
      .containsExactly(0, 0, 1)
      .inOrder()
    assertThat(withNewRow).isEqualTo(
      EntityReplaceAllResult(
        inserted = 1,
        updated = 0,
        deleted = 0,
        unchanged = 1
      )
    )
    assertThat(database.strings("SELECT id || ' ' || text || ' ' || ifnull(real, '') FROM value ORDER BY id"))
      .containsExactly("a text 2.5", "b new ")
      .inOrder()
  }

  @Test
  fun `ignored null values are compared with one statement`() = values { database ->
    val stored = Value(
      id = "a",
      text = "text",
      real = 1.5,
      flag = true
    )
    val withoutValues = listOf(
      stored.copy(text = null),
      stored.copy(real = null),
      stored.copy(real = Double.NaN),
      stored.copy(
        text = null,
        flag = null
      )
    )

    val results = listOf(true, false).associateWith { hasBlobs ->
      val adapter = valueAdapter(hasBlobs)
      database
        .replaceValues(stored, adapter = adapter)
        .execute()
      statements.clear()
      val updated = withoutValues.map {
        database
          .replaceValues(it, adapter = adapter)
          .ignoreNullValues()
          .execute()
          .updated
      }
      updated to statements
        .filter { it.startsWith(MATCH) }
        .distinct()
        .size
    }

    val unchanged = listOf(0, 0, 0, 0)
    assertThat(results).isEqualTo(
      mapOf(
        true to (unchanged to 1),
        false to (
            unchanged to when (kind) {
              DriverKind.CURSOR_WINDOWS -> 0
              else -> 1
            }
        )
      )
    )
  }

  @Test
  fun `stored values of every type are compared as SQLite stores them`() {
    val stored = Value(
      id = "a",
      text = "é",
      real = 0.0,
      flag = false,
      blob = "ab"
    )
    val changes = mapOf(
      "same" to stored.copy(),
      "text" to stored.copy(text = "É"),
      "real" to stored.copy(real = 3.5),
      "flag" to stored.copy(flag = true),
      "blob" to stored.copy(blob = "ac"),
      "no text" to stored.copy(text = null),
      "no real" to stored.copy(real = null),
      "no flag" to stored.copy(flag = null),
      "no blob" to stored.copy(blob = null)
    )
    val expected = changes.mapValues { (label, _) ->
      when (label) {
        "same" -> 0
        else -> 1
      }
    }
    for (hasBlobs in listOf(true, false)) {
      values { database ->
        fun replaceWith(value: Value) = database
          .replaceValues(value, adapter = valueAdapter(hasBlobs))
          .execute()
          .updated

        val updates = changes.mapValues { (_, changed) ->
          replaceWith(stored)
          listOf(replaceWith(changed), replaceWith(stored))
        }

        assertWithMessage("has BLOBs: $hasBlobs")
          .that(updates)
          .isEqualTo(expected.mapValues { (_, updated) -> listOf(updated, updated) })
      }
    }
  }

  @Test
  fun `equal related objects are written once and the last of different ones is kept`() = library { database ->
    database.execSQL(
      "CREATE TRIGGER log_author AFTER UPDATE ON author BEGIN INSERT INTO log VALUES (new.name); END"
    )

    database
      .replaceBooks(
        DUNE.copy(author = ADA.copy(name = "Ada L.")),
        EMMA.copy(author = ADA.copy(name = "Ada L.")),
        IVANHOE,
        ULYSSES.copy(author = ADA.copy(name = "Ada K."))
      )
      .execute()

    assertThat(database.strings("SELECT entry FROM log"))
      .containsExactly("Ada L.", "Ada K.")
      .inOrder()
  }

  @Test
  fun `an unchanged list runs few statements`() = library { database ->
    fun books() = Array(50) { index ->
      book(
        id = index + 1L,
        title = "Book $index",
        author = ADA.copy()
      )
    }
    database
      .replaceBooks(*books())
      .execute()
    statements.clear()

    database
      .replaceBooks(*books())
      .execute()

    assertThat(statements).hasSize(
      when (kind) {
        DriverKind.CURSOR_WINDOWS -> 3
        else -> 54
      }
    )
  }

  @Test
  fun `reads and writes are logged with the rows they affect`() = values { database ->
    database.execSQL("INSERT INTO value VALUES ('1', 'a', 1, 1, NULL), ('2', 'b', 1, 1, NULL), ('3', 'c', 1, 1, NULL)")
    fun value(id: String, text: String) = Value(
      id = id,
      text = text,
      real = 1.0,
      flag = true
    )

    val messages = withLogger(loggingEnabled = true) { logger ->
      repeat(2) {
        database
          .replaceValues(value(id = "1", text = "a"), value(id = "2", text = "B"), value(id = "4", text = "d"))
          .execute()
      }
      logger
        .untimedMessages()
        .filter { it.startsWith("QUERY") || it.startsWith("STATEMENT") || it.startsWith("TRIGGER") }
    }

    val match = "QUERY <time>: SELECT IFNULL((SELECT text IS ? AND real IS ? AND flag IS ? AND blob IS ? " +
        """FROM main."value" WHERE "id"=?), -1)"""
    val (scope, matches) = when (kind) {
      DriverKind.CURSOR_WINDOWS -> """text, real, flag, blob, "id"""" to emptyList()
      else -> """"id"""" to listOf(match)
    }
    val read = """QUERY <time>, 3 rows: SELECT $scope FROM "main"."value""""
    assertThat(messages)
      .containsExactly(
        read,
        """STATEMENT <time>, 1 row: DELETE FROM main."value" WHERE "id" IN (?)""",
        *(matches + matches).toTypedArray(),
        """STATEMENT <time>, 1 row: UPDATE main."value" SET text=?, real=?, flag=?, blob=? WHERE id=?""",
        """STATEMENT <time>, 1 row: INSERT INTO main."value" (id, text, real, flag, blob) VALUES (?, ?, ?, ?, ?)""",
        "TRIGGER [value]",
        read,
        *List(3) { matches }.flatten().toTypedArray()
      )
      .inOrder()
  }

  @Test
  fun `a row is compared after rows that differ and rows that do not`() = values { database ->
    val stored = List(6) { index ->
      Value(
        id = "$index",
        text = "text"
      )
    }
    val changed = stored.mapIndexed { index, value ->
      when (index) {
        1, 2, 4 -> value.copy(text = "changed")
        else -> value
      }
    }
    val results = listOf(stored, changed).map {
      database
        .replaceValues(*it.toTypedArray())
        .execute()
    }

    assertThat(results.last()).isEqualTo(
      EntityReplaceAllResult(
        inserted = 0,
        updated = 3,
        deleted = 0,
        unchanged = 3
      )
    )
    assertThat(database.strings("SELECT id || text FROM value ORDER BY id"))
      .containsExactly("0text", "1changed", "2changed", "3text", "4changed", "5text")
      .inOrder()
  }

  @Test
  fun `objects with the same key are written one after the other`() = library { database ->
    val result = database
      .replaceBooks(DUNE, DUNE.copy(title = "Dune II"), DUNE.copy(title = "Dune II"), ULYSSES, ULYSSES.copy())
      .execute()

    assertThat(result).isEqualTo(
      EntityReplaceAllResult(
        inserted = 1,
        updated = 1,
        deleted = 2,
        unchanged = 3
      )
    )
    assertThat(database.strings("SELECT title FROM book ORDER BY id"))
      .containsExactly("Dune II", "Ulysses")
      .inOrder()
  }

  @Test
  fun `any number of stored rows outside the scope is found`() = values { database ->
    val table = testTable<Value>("value")
    val values = List(2500) { index ->
      Value(
        id = "$index",
        text = "text"
      )
    }
    val writes = listOf(values, values, values.map { it.copy(text = "changed") }).map {
      database
        .replaceAll(
          adapter = VALUE_ADAPTER,
          table = table,
          entities = it
        )
        .where(
          testStringKey(
            table = table,
            name = "id"
          ) IS "7"
        )
        .execute()
    }

    assertThat(writes)
      .containsExactly(
        EntityReplaceAllResult(
          inserted = 2500,
          updated = 0,
          deleted = 0,
          unchanged = 0
        ),
        EntityReplaceAllResult(
          inserted = 0,
          updated = 0,
          deleted = 0,
          unchanged = 2500
        ),
        EntityReplaceAllResult(
          inserted = 0,
          updated = 2500,
          deleted = 0,
          unchanged = 0
        )
      )
      .inOrder()
  }

  @Test
  fun `new objects of a scope are looked up together`() = values { database ->
    val table = testTable<Value>("value")
    val values = List(50) { index -> Value(id = "$index") }

    for (hasBlobs in listOf(true, false)) {
      statements.clear()
      val result = database
        .replaceAll(
          adapter = valueAdapter(hasBlobs),
          table = table,
          entities = values
        )
        .where(
          testStringKey(
            table = table,
            name = "id"
          ) IS "other"
        )
        .execute()
      val matches = statements.count { it.startsWith(MATCH) }
      database.execSQL("DELETE FROM value")

      assertWithMessage("has BLOBs: $hasBlobs")
        .that(result.inserted to matches)
        .isEqualTo(50 to 0)
    }
  }

  @Test
  fun `a row that a trigger changes during the operation is written back`() {
    val triggers = mapOf(
      "after an update" to (
          TRIGGER("retitle") AFTER UPDATE ON BOOK WHEN { OLD.ID IS_NOT 2L } BEGIN {
            UPDATE TABLE BOOK SET (BOOK.TITLE to "By trigger") WHERE (BOOK.ID IS 2L)
          }
          ),
      "after a deletion" to (
          TRIGGER("retitle") AFTER DELETE ON BOOK BEGIN {
            UPDATE TABLE BOOK SET (BOOK.TITLE to "By trigger") WHERE (BOOK.ID IS 2L)
          }
          )
    )
    for ((label, trigger) in triggers) {
      database(
        "CREATE TABLE book (id INTEGER PRIMARY KEY, title TEXT NOT NULL, author INTEGER NOT NULL)",
        "CREATE TABLE author (id INTEGER PRIMARY KEY, name TEXT NOT NULL)",
        "INSERT INTO author VALUES (1, 'Ada')",
        "INSERT INTO book VALUES (1, 'Old', 1), (2, 'Emma', 1), (9, 'Stale', 1)",
        triggers = listOf(trigger),
        tableCount = 2
      ) { database ->
        database
          .replaceBooks(DUNE, EMMA)
          .execute()

        assertWithMessage(label)
          .that(database.strings("SELECT title FROM book ORDER BY id"))
          .containsExactly("Dune", "Emma")
          .inOrder()
      }
    }
  }

  @Test
  fun `a related row that a trigger changes before its table is read is written back`() = library(
    TRIGGER("rename") AFTER UPDATE ON BOOK WHEN { OLD.ID IS 2L } BEGIN {
      UPDATE TABLE AUTHOR SET (AUTHOR.NAME to "By trigger") WHERE (AUTHOR.ID IS ADA.id)
    }
  ) { database ->
    val adapter = bookAdapter { book -> book.author.takeIf { it == ADA } }

    database
      .replaceAll(
        adapter = adapter,
        table = BOOK,
        entities = listOf(
          DUNE.copy(
            title = "Dune, revised",
            author = WALTER
          ),
          EMMA.copy(title = "Emma, revised"),
          IVANHOE.copy(author = ADA)
        )
      )
      .execute()

    assertThat(database.strings("SELECT name FROM author WHERE id = 1")).containsExactly("Ada")
  }

  @Test
  fun `rows without an ID match no object`() = values { database ->
    val withoutId = Value(
      id = null,
      text = "new"
    )

    val results = List(2) {
      database
        .replaceValues(withoutId, Value(id = "a"))
        .execute()
    }

    assertThat(results)
      .containsExactly(
        EntityReplaceAllResult(
          inserted = 2,
          updated = 0,
          deleted = 0,
          unchanged = 0
        ),
        EntityReplaceAllResult(
          inserted = 1,
          updated = 0,
          deleted = 1,
          unchanged = 1
        )
      )
      .inOrder()
    assertThat(database.strings("SELECT count(*) FROM value")).containsExactly("2")
  }

  @Test
  fun `a new object takes over the unique value of a deleted row`() = library { database ->
    val result = database
      .replaceAll(
        adapter = AUTHOR_ADAPTER,
        table = AUTHOR,
        entities = listOf(ADA, WALTER.copy(id = 5))
      )
      .execute()

    assertThat(result).isEqualTo(
      EntityReplaceAllResult(
        inserted = 1,
        updated = 0,
        deleted = 1,
        unchanged = 1
      )
    )
  }

  @Test
  fun `a row that moves away from a deleted parent keeps its children`() {
    val actions = mapOf(
      "CASCADE" to cascadingForeignKey(
        table = "folder",
        referencedTable = "folder"
      ),
      "NO ACTION" to GeneratedForeignKey(
        table = "folder",
        columns = arrayOf("parent"),
        referencedTable = "folder",
        referencedColumns = arrayOf("id")
      )
    )
    for ((action, foreignKey) in actions) {
      folders(
        action = action,
        foreignKey = foreignKey
      ) { database ->
        database.execSQL("INSERT INTO folder VALUES (1, NULL), (2, 1), (3, NULL)")
        database.execSQL("INSERT INTO file VALUES (10, 2)")

        val result = database
          .replaceFolders(
            listOf(
              Folder(
                id = 2,
                parent = 3
              ),
              Folder(id = 3)
            )
          )
          .execute()

        assertWithMessage(action)
          .that(result)
          .isEqualTo(
            EntityReplaceAllResult(
              inserted = 0,
              updated = 1,
              deleted = 1,
              unchanged = 1
            )
          )
        assertWithMessage(action)
          .that(database.strings("SELECT id FROM file"))
          .containsExactly("10")
      }
    }
  }

  @Test
  fun `a row that moves away from a parent whose trigger deletes children is kept`() {
    val folder = testTable<Folder>("folder")
    database(
      "CREATE TABLE folder (id INTEGER PRIMARY KEY, parent INTEGER)",
      "CREATE TABLE file (id INTEGER PRIMARY KEY, folder INTEGER)",
      triggers = listOf(
        TRIGGER("delete_children") AFTER DELETE ON folder BEGIN {
          (DELETE RAW "DELETE FROM folder WHERE parent = old.id").notifies(folder)
        },
        TRIGGER("delete_files") AFTER DELETE ON folder BEGIN {
          (DELETE RAW "DELETE FROM file WHERE folder = old.id").notifies(testTable<Unit>("file"))
        }
      )
    ) { database ->
      database.execSQL("INSERT INTO folder VALUES (1, NULL), (2, 1)")
      database.execSQL("INSERT INTO file VALUES (10, 2)")

      database
        .replaceFolders(listOf(Folder(id = 2)))
        .execute()

      assertThat(database.strings("SELECT id FROM file")).containsExactly("10")
    }
  }

  @Test
  fun `a related object that moves away from a deleted row keeps its children`() = database(
    "CREATE TABLE project (id INTEGER PRIMARY KEY, lead INTEGER)",
    "CREATE TABLE person (id INTEGER PRIMARY KEY, project INTEGER REFERENCES project(id) ON DELETE CASCADE)",
    "CREATE TABLE note (id INTEGER PRIMARY KEY, person INTEGER REFERENCES person(id) ON DELETE CASCADE)",
    foreignKeys = listOf(
      cascadingForeignKey(
        table = "person",
        referencedTable = "project"
      ),
      cascadingForeignKey(
        table = "note",
        referencedTable = "person"
      )
    ),
    tableCount = 2
  ) { database ->
    database.execSQL("INSERT INTO project VALUES (1, 5), (2, NULL)")
    database.execSQL("INSERT INTO person VALUES (5, 1)")
    database.execSQL("INSERT INTO note VALUES (9, 5)")
    val personAdapter = StoredAdapter<Person>(
      tableName = "person",
      tablePosition = 1,
      columns = listOf("id" readBy Person::id, "project" readBy Person::project)
    )

    database
      .replaceAll(
        adapter = RelatedAdapter<Project, Person>(
          tableName = "project",
          tablePosition = 0,
          columns = listOf("id" readBy Project::id, "lead" readBy { it.lead.id }),
          triggerTableNames = arrayOf("project", "person"),
          relatedAdapter = personAdapter,
          related = Project::lead
        ),
        table = testTable("project"),
        entities = listOf(
          Project(
            id = 2,
            lead = Person(
              id = 5,
              project = 2
            )
          )
        )
      )
      .execute()

    assertThat(database.strings("SELECT id FROM note")).containsExactly("9")
  }

  @Test
  fun `any number of rows that reference each other is deleted together`() = folders(
    action = "NO ACTION",
    foreignKey = GeneratedForeignKey(
      table = "folder",
      columns = arrayOf("parent"),
      referencedTable = "folder",
      referencedColumns = arrayOf("id")
    )
  ) { database ->
    val chain = List(3000) { index ->
      Folder(
        id = index + 1L,
        parent = index
          .toLong()
          .takeIf { it > 0 }
      )
    }

    val results = listOf(chain, listOf(Folder(id = 5000)), chain, chain.take(1)).map {
      database
        .replaceFolders(it)
        .execute()
    }

    assertThat(results.map(EntityReplaceAllResult::deleted))
      .containsExactly(0, 3000, 1, 2999)
      .inOrder()
    assertThat(database.strings("SELECT id FROM folder")).containsExactly("1")
  }

  @Test
  fun `a failure undoes every change and leaves no notification in the outer transaction`() = library { database ->
    val before = database.strings("SELECT id || title FROM book")
    val triggers = database.connection.recordTriggers()

    database.connection.newTransaction().use { transaction ->
      assertThrows(SQLiteException::class.java) {
        database
          .replaceBooks(DUNE.copy(title = "Changed"), ULYSSES.copy(title = "Changed"))
          .execute()
      }
      transaction.markSuccessful()
    }

    assertThat(database.strings("SELECT id || title FROM book")).isEqualTo(before)
    assertThat(triggers.triggers).isEmpty()
  }

  @Test
  fun `a deletion that fails halfway deletes nothing`() = library { database ->
    database.execSQL(
      "CREATE TRIGGER guard BEFORE DELETE ON book WHEN old.id = 3 BEGIN SELECT RAISE(FAIL, 'kept'); END"
    )

    assertThrows(SQLiteException::class.java) {
      database
        .replaceBooks()
        .execute()
    }

    assertThat(database.strings("SELECT id FROM book")).containsExactly("1", "2", "3")
  }

  @Test
  fun `a trigger that ignores a write fails the operation and one that ignores a deletion keeps the row`() =
    library(
      TRIGGER("keep_title") BEFORE UPDATE ON BOOK BEGIN { RAISE(IGNORE) }
    ) { database ->
      database.execSQL(
        """
          CREATE TRIGGER keep_book BEFORE DELETE ON book BEGIN
            INSERT INTO log VALUES ('kept ' || old.id);
            SELECT RAISE(IGNORE);
          END
        """
      )
      val triggers = database.connection.recordTriggers()

      val result = database
        .replaceBooks(DUNE, EMMA)
        .execute()
      assertThrows(OperationFailedException::class.java) {
        database
          .replaceBooks(DUNE.copy(title = "Changed"))
          .execute()
      }

      assertThat(result.deleted).isEqualTo(0)
      assertThat(database.strings("SELECT title FROM book")).containsExactly("Dune", "Emma", "Ivanhoe")
      assertThat(database.strings("SELECT entry FROM log")).containsExactly("kept 3")
      assertThat(triggers.triggers).containsExactly(setOf("book"))
    }

  @Test
  fun `cancelling undoes the operation`() = library { database ->
    val before = database.strings("SELECT id || title FROM book")

    for ((operation, uncancelledChecks) in listOf(
      database.replaceBooks(DUNE.copy(title = "Changed"), EMMA) to 1,
      database.replaceBooks(DUNE.copy(title = "Changed"), EMMA) to 2,
      database.replaceBooks() to 0
    )) {
      var checks = 0
      assertThrows(CancellationException::class.java) {
        (operation as ReplaceAllBuilder<*>)
          .deferred()
          .execute { checks++ >= uncancelledChecks }
      }
      assertThat(database.strings("SELECT id || title FROM book")).isEqualTo(before)
    }
  }

  @Test
  fun `the ID that SQLite gives a new related object is stored`() = database(
    "CREATE TABLE owner (id INTEGER PRIMARY KEY, name TEXT NOT NULL)",
    "CREATE TABLE pet (id INTEGER PRIMARY KEY, owner INTEGER NOT NULL)",
    tableCount = 2
  ) { database ->
    database.execSQL("INSERT INTO owner VALUES (40, 'Ada')")
    val adapter = RelatedAdapter<Pet, Owner>(
      tableName = "pet",
      tablePosition = 0,
      columns = listOf("id" readBy Pet::id, "owner" readBy { it.owner.id ?: -1 }),
      triggerTableNames = arrayOf("pet", "owner"),
      relatedAdapter = StoredAdapter(
        tableName = "owner",
        tablePosition = 1,
        columns = listOf("id" readBy Owner::id, "name" readBy Owner::name),
        generatesId = true
      ),
      generatedIdColumnName = "owner",
      related = Pet::owner
    )

    database
      .replaceAll(
        adapter = adapter,
        table = testTable("pet"),
        entities = listOf(
          Pet(
            id = 1,
            owner = Owner(
              id = null,
              name = "Grace"
            )
          ),
          Pet(
            id = 2,
            owner = Owner(
              id = 40,
              name = "Ada"
            )
          )
        )
      )
      .execute()

    assertThat(database.strings("SELECT id || ' ' || owner FROM pet ORDER BY id"))
      .containsExactly("1 41", "2 40")
      .inOrder()
  }

  @Test
  fun `new objects with the same default ID are all inserted`() = nodes { database ->
    val repeated = Node(id = 0)
    val nodes = listOf(repeated, repeated, Node(id = 0), Node(id = 0))

    val result = database
      .replaceNodes(nodes)
      .execute()

    assertThat(result).isEqualTo(
      EntityReplaceAllResult(
        inserted = 3,
        updated = 0,
        deleted = 1,
        unchanged = 1
      )
    )
    assertThat(nodes.map(Node::id))
      .containsExactly(6L, 6L, 7L, 8L)
      .inOrder()
  }

  @Test
  fun `an object can refer to an object that gets its ID in the same list`() = nodes { database ->
    for ((label, parent) in mapOf(
      "without an ID" to Node(
        id = null,
        path = "new"
      ),
      "copied with the ID of its original" to Node(
        id = 5,
        path = "copy"
      )
    )) {
      database.execSQL("INSERT OR REPLACE INTO node VALUES (5, 'original', NULL), (9, 'child', 5)")

      database
        .replaceNodes(
          listOf(
            parent,
            Node(
              id = 9,
              path = "child",
              parent = parent
            )
          )
        )
        .byColumn(
          testStringKey(
            table = testTable<Node>("node"),
            name = "path"
          )
        )
        .execute()

      assertWithMessage(label)
        .that(database.strings("SELECT p.path FROM node c JOIN node p ON p.id = c.parent WHERE c.path = 'child'"))
        .containsExactly(parent.path)
    }
  }

  private fun nodes(test: (TestDatabase) -> Unit) = database(
    "CREATE TABLE node (id INTEGER PRIMARY KEY AUTOINCREMENT, path TEXT UNIQUE, parent INTEGER)",
    "INSERT INTO node VALUES (5, NULL, NULL)",
    test = test
  )

  private fun library(
    vararg triggers: TriggerDefinition,
    test: (TestDatabase) -> Unit
  ) = database(
    "CREATE TABLE author (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)",
    "CREATE TABLE book (id INTEGER PRIMARY KEY, title TEXT NOT NULL UNIQUE, author INTEGER NOT NULL)",
    "CREATE TABLE log (entry TEXT)",
    "INSERT INTO author VALUES (1, 'Ada'), (2, 'Walter')",
    "INSERT INTO book VALUES (1, 'Dune', 1), (2, 'Emma', 1), (3, 'Ivanhoe', 2)",
    triggers = triggers.asList(),
    tableCount = 2,
    test = test
  )

  private fun values(test: (TestDatabase) -> Unit) = database(
    "CREATE TABLE value (id TEXT PRIMARY KEY, text TEXT, real REAL, flag INTEGER, blob BLOB)",
    test = test
  )

  private fun folders(
    action: String,
    foreignKey: GeneratedForeignKey,
    test: (TestDatabase) -> Unit
  ) = database(
    "CREATE TABLE folder (id INTEGER PRIMARY KEY, parent INTEGER REFERENCES folder(id) ON DELETE $action)",
    "CREATE INDEX folder_parent ON folder (parent)",
    "CREATE TABLE file (id INTEGER PRIMARY KEY, folder INTEGER REFERENCES folder(id) ON DELETE CASCADE)",
    foreignKeys = listOf(
      foreignKey,
      cascadingForeignKey(
        table = "file",
        referencedTable = "folder"
      )
    ),
    test = test
  )

  private fun database(
    vararg schema: String,
    foreignKeys: List<GeneratedForeignKey> = emptyList(),
    triggers: List<TriggerDefinition> = emptyList(),
    tableCount: Int = 1,
    test: (TestDatabase) -> Unit
  ) = TestDatabase(
    *schema,
    triggers = triggers,
    foreignKeys = foreignKeys,
    driver = RecordingDriver(
      executed = statements,
      kind = kind
    ),
    tableCount = tableCount
  ).use { database ->
    database.execSQL("PRAGMA foreign_keys=ON")
    test(database)
  }

  private fun <M> TestDatabase.replaceAll(
    adapter: EntityDefaultIdentityAdapter<M>,
    table: Table<M>,
    entities: List<M>
  ) = ReplaceAllBuilder(
    adapter = adapter,
    table = table,
    entities = entities
  )
    .usingConnection(connection)

  private fun TestDatabase.replaceBooks(vararg books: Book) = replaceAll(
    adapter = BOOK_ADAPTER,
    table = BOOK,
    entities = books.asList()
  )

  private fun TestDatabase.replaceValues(
    vararg values: Value,
    adapter: StoredAdapter<Value> = VALUE_ADAPTER
  ) = replaceAll(
    adapter = adapter,
    table = testTable("value"),
    entities = values.asList()
  )

  private fun TestDatabase.replaceFolders(folders: List<Folder>) = replaceAll(
    adapter = FOLDER_ADAPTER,
    table = testTable("folder"),
    entities = folders
  )

  private fun TestDatabase.replaceNodes(nodes: List<Node>) = replaceAll(
    adapter = NodeAdapter(),
    table = testTable("node"),
    entities = nodes
  )

  private fun TestDatabase.strings(sql: String) = query(sql) { it.getText(0) }

  private data class Folder(
    val id: Long,
    val parent: Long? = null
  )

  private class Node(
    var id: Long?,
    val path: String? = null,
    val parent: Node? = null
  )

  private class NodeAdapter : StoredAdapter<Node>(
    tableName = "node",
    tablePosition = 0,
    columns = listOf(
      "id" readBy Node::id,
      "path" readBy Node::path,
      "parent" readBy { node ->
        node.parent?.let { it.id ?: throw OperationFailedException("""Relationship "parent" resolved to a NULL ID""") }
      }
    ),
    generatesId = true
  ), EntityGeneratedIdAdapter<Node> {
    override fun assignGeneratedId(entity: Node, rowId: Long) {
      entity.id = rowId
    }
  }

  private data class Person(
    val id: Long,
    val project: Long
  )

  private data class Project(
    val id: Long,
    val lead: Person
  )

  private data class Owner(
    val id: Long?,
    val name: String
  )

  private data class Pet(
    val id: Long,
    val owner: Owner
  )

  private data class Value(
    val id: String?,
    val text: String? = null,
    val real: Double? = null,
    val flag: Boolean? = null,
    val blob: String? = null
  )

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun kinds() = listOf(DriverKind.SEPARATE_ROWS, DriverKind.CURSOR_WINDOWS)

    private const val MATCH = "SELECT IFNULL(("

    private val ADA = Author(
      id = 1,
      name = "Ada",
      publisher = null
    )
    private val WALTER = Author(
      id = 2,
      name = "Walter",
      publisher = null
    )
    private val DUNE = book(
      id = 1,
      title = "Dune",
      author = ADA
    )
    private val EMMA = book(
      id = 2,
      title = "Emma",
      author = ADA
    )
    private val IVANHOE = book(
      id = 3,
      title = "Ivanhoe",
      author = WALTER
    )
    private val ULYSSES = book(
      id = 4,
      title = "Ulysses",
      author = ADA
    )

    private val AUTHOR_ADAPTER = StoredAdapter(
      tableName = "author",
      tablePosition = 1,
      columns = listOf("id" readBy Author::id, "name" readBy Author::name)
    )
    private val BOOK_ADAPTER = bookAdapter(related = Book::author)
    private val VALUE_ADAPTER = valueAdapter(hasBlobs = false)
    private val FOLDER_ADAPTER = StoredAdapter(
      tableName = "folder",
      tablePosition = 0,
      columns = listOf("id" readBy Folder::id, "parent" readBy Folder::parent)
    )

    private fun bookAdapter(related: (Book) -> Author?) = RelatedAdapter(
      tableName = "book",
      tablePosition = 0,
      columns = listOf(
        "id" readBy Book::id,
        "title" readBy Book::title,
        "author" readBy { it.author.id }
      ),
      triggerTableNames = arrayOf("book", "author"),
      relatedAdapter = AUTHOR_ADAPTER,
      related = related
    )

    private fun valueAdapter(hasBlobs: Boolean) = StoredAdapter(
      tableName = "value",
      tablePosition = 0,
      columns = listOf(
        "id" readBy Value::id,
        "text" readBy Value::text,
        "real" readBy Value::real,
        "flag" readBy Value::flag,
        "blob" readBy { it.blob?.encodeToByteArray() }
      ),
      hasBlobs = hasBlobs
    )

    private fun book(id: Long, title: String, author: Author) = Book(
      id = id,
      title = title,
      author = author
    )
  }
}
