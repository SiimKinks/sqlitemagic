package com.siimkinks.sqlitemagic

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_REPLACE
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.CASCADE
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.NO_ACTION
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.RESTRICT
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.SET_DEFAULT
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.SET_NULL
import com.siimkinks.sqlitemagic.internal.GeneratedForeignKey
import org.junit.Test

internal class ForeignKeyNotificationTest {
  @Test
  fun `writes notify the tables that foreign key actions change`() {
    data class Case(
      val label: String,
      val foreignKeys: List<GeneratedForeignKey>,
      val triggers: List<TriggerDefinition> = emptyList(),
      val write: (DbConnection) -> Any?,
      val expected: Set<String>
    )

    val deletePublisher = { connection: DbConnection ->
      (DELETE FROM PUBLISHER WHERE (PUBLISHER.ID IS 1L)).usingConnection(connection).execute()
    }
    val changePublisherId = { connection: DbConnection ->
      (UPDATE TABLE PUBLISHER SET (PUBLISHER.ID to 5L) WHERE (PUBLISHER.ID IS 1L)).usingConnection(connection).execute()
    }
    val updatedAuthor = TRIGGER("updated_author") AFTER UPDATE ON AUTHOR BEGIN {
      INSERT INTO SERIES COLUMNS SERIES.NAME VALUES "updated"
    }
    val deletedAuthor = TRIGGER("deleted_author") AFTER DELETE ON AUTHOR BEGIN {
      INSERT INTO SERIES COLUMNS SERIES.NAME VALUES "deleted"
    }
    listOf(
      Case(
        label = "delete that clears references stops at the changed rows",
        foreignKeys = listOf(
          authorToPublisher(onDelete = SET_NULL),
          bookToAuthor(onDelete = CASCADE)
        ),
        triggers = listOf(deletedAuthor),
        write = deletePublisher,
        expected = setOf("publisher", "author")
      ),
      Case(
        label = "delete that resets references runs update triggers",
        foreignKeys = listOf(authorToPublisher(onDelete = SET_DEFAULT)),
        triggers = listOf(updatedAuthor),
        write = deletePublisher,
        expected = setOf("publisher", "author", "series")
      ),
      Case(
        label = "delete that cascades through two tables",
        foreignKeys = listOf(
          authorToPublisher(onDelete = CASCADE),
          bookToAuthor(onDelete = CASCADE)
        ),
        write = deletePublisher,
        expected = setOf("publisher", "author", "book")
      ),
      Case(
        label = "delete that no action follows",
        foreignKeys = listOf(
          authorToPublisher(onDelete = NO_ACTION),
          bookToPublisher(onDelete = RESTRICT)
        ),
        write = {
          (DELETE FROM PUBLISHER WHERE (PUBLISHER.ID IS 3L)).usingConnection(it).execute()
        },
        expected = setOf("publisher")
      ),
      Case(
        label = "delete in a table that references itself",
        foreignKeys = listOf(
          GeneratedForeignKey(
            table = "author",
            columns = arrayOf("publisher"),
            referencedTable = "author",
            referencedColumns = arrayOf("id"),
            onDelete = SET_NULL
          )
        ),
        triggers = listOf(updatedAuthor),
        write = { (DELETE FROM AUTHOR WHERE (AUTHOR.ID IS 1L)).usingConnection(it).execute() },
        expected = setOf("author", "series")
      ),
      Case(
        label = "update of a referenced column",
        foreignKeys = listOf(authorToPublisher(onUpdate = CASCADE)),
        triggers = listOf(updatedAuthor, deletedAuthor),
        write = changePublisherId,
        expected = setOf("publisher", "author", "series")
      ),
      Case(
        label = "update that changes a referenced column of the next table",
        foreignKeys = listOf(
          authorToPublisher(onUpdate = CASCADE),
          bookToAuthor(
            referencedColumn = "publisher",
            onUpdate = CASCADE
          )
        ),
        write = changePublisherId,
        expected = setOf("publisher", "author", "book")
      ),
      Case(
        label = "update that leaves the referenced column of the next table",
        foreignKeys = listOf(
          authorToPublisher(onUpdate = SET_NULL),
          bookToAuthor(onUpdate = CASCADE)
        ),
        write = changePublisherId,
        expected = setOf("publisher", "author")
      ),
      Case(
        label = "update of another column",
        foreignKeys = listOf(authorToPublisher(onUpdate = CASCADE)),
        write = {
          (UPDATE TABLE PUBLISHER SET (PUBLISHER.NAME to "New") WHERE (PUBLISHER.ID IS 1L))
            .usingConnection(it)
            .execute()
        },
        expected = setOf("publisher")
      ),
      Case(
        label = "insert",
        foreignKeys = listOf(
          authorToPublisher(
            onDelete = CASCADE,
            onUpdate = CASCADE
          )
        ),
        write = { (INSERT INTO PUBLISHER COLUMNS PUBLISHER.NAME VALUES "New").usingConnection(it).execute() },
        expected = setOf("publisher")
      ),
      Case(
        label = "update or replace that deletes and updates",
        foreignKeys = listOf(
          authorToPublisher(onDelete = SET_NULL),
          bookToPublisher(onUpdate = CASCADE)
        ),
        write = {
          UPDATE
            .OR(CONFLICT_REPLACE)
            .TABLE(PUBLISHER)
            .SET(PUBLISHER.ID, 1L)
            .WHERE(PUBLISHER.ID IS 3L)
            .usingConnection(it)
            .execute()
        },
        expected = setOf("publisher", "author", "book")
      ),
      Case(
        label = "upsert whose earlier clause updates a referenced column",
        foreignKeys = listOf(authorToPublisher(onUpdate = CASCADE)),
        write = {
          INSERT
            .INTO(PUBLISHER)
            .COLUMNS(PUBLISHER.ID, PUBLISHER.NAME)
            .VALUES(1L, "Tor")
            .ON_CONFLICT(PUBLISHER.ID)
            .DO_UPDATE
            .SET(PUBLISHER.ID, 5L)
            .ON_CONFLICT(PUBLISHER.NAME)
            .DO_NOTHING()
            .usingConnection(it)
            .execute()
        },
        expected = setOf("publisher", "author")
      ),
      Case(
        label = "upsert that updates another column",
        foreignKeys = listOf(
          authorToPublisher(
            onDelete = CASCADE,
            onUpdate = CASCADE
          )
        ),
        write = {
          INSERT
            .INTO(PUBLISHER)
            .COLUMNS(PUBLISHER.ID, PUBLISHER.NAME)
            .VALUES(1L, "New")
            .ON_CONFLICT(PUBLISHER.ID)
            .DO_UPDATE
            .SET(PUBLISHER.NAME, PUBLISHER.NAME.EXCLUDED)
            .usingConnection(it)
            .execute()
        },
        expected = setOf("publisher")
      ),
      Case(
        label = "raw statement",
        foreignKeys = listOf(
          authorToPublisher(onDelete = CASCADE),
          bookToPublisher(onUpdate = CASCADE)
        ),
        write = {
          (DELETE RAW "DELETE FROM publisher WHERE id = 3")
            .notifies(PUBLISHER)
            .usingConnection(it)
            .execute()
        },
        expected = setOf("publisher", "author", "book")
      ),
      Case(
        label = "trigger that changes a referenced column",
        foreignKeys = listOf(authorToPublisher(onUpdate = CASCADE)),
        triggers = listOf(
          TRIGGER("new_series") AFTER INSERT ON SERIES BEGIN {
            UPDATE TABLE PUBLISHER SET (PUBLISHER.ID to PUBLISHER.ID + 10L)
          }
        ),
        write = { (INSERT INTO SERIES COLUMNS SERIES.NAME VALUES "New").usingConnection(it).execute() },
        expected = setOf("series", "publisher", "author")
      )
    ).forEach { case ->
      TestDatabase(
        *library(case.foreignKeys),
        triggers = case.triggers,
        foreignKeys = case.foreignKeys
      ).use { database ->
        database.execSQL("PRAGMA foreign_keys = ON")
        val recorder = database.connection.recordTriggers()

        case.write(database.connection)

        assertWithMessage(case.label)
          .that(recorder.triggers)
          .containsExactly(case.expected)
      }
    }
  }

  @Test
  fun `entity updates follow update actions only when they set a referenced column`() {
    val expected = mapOf(
      "id" to listOf(setOf("books"), setOf("books"), setOf("books")),
      "key" to listOf(setOf("books"), setOf("books", "chapters"), setOf("books", "chapters"))
    )

    assertThat(
      expected.mapValues { (column) ->
        val recording = RecordingDbConnection(
          sqliteConnection = RecordingSQLiteConnection(),
          foreignKeys = listOf(
            GeneratedForeignKey(
              table = "chapters",
              columns = arrayOf("book"),
              referencedTable = "books",
              referencedColumns = arrayOf(column),
              onUpdate = CASCADE,
              isKeySetByEntityUpdates = column == "key"
            )
          )
        )
        val adapter = TestAdapter()
        adapter
          .insert(TestEntity())
          .usingConnection(recording.dbConnection)
          .execute()
        adapter
          .update(TestEntity())
          .usingConnection(recording.dbConnection)
          .execute()
        adapter
          .bulkPersist(listOf(TestEntity()))
          .usingConnection(recording.dbConnection)
          .execute()
        recording.triggers
      }
    ).isEqualTo(expected)
  }
}

private fun authorToPublisher(
  onDelete: ForeignKeyAction = NO_ACTION,
  onUpdate: ForeignKeyAction = NO_ACTION
) = GeneratedForeignKey(
  table = "author",
  columns = arrayOf("publisher"),
  referencedTable = "publisher",
  referencedColumns = arrayOf("id"),
  onDelete = onDelete,
  onUpdate = onUpdate
)

private fun bookToAuthor(
  referencedColumn: String = "id",
  onDelete: ForeignKeyAction = NO_ACTION,
  onUpdate: ForeignKeyAction = NO_ACTION
) = GeneratedForeignKey(
  table = "book",
  columns = arrayOf("author"),
  referencedTable = "author",
  referencedColumns = arrayOf(referencedColumn),
  onDelete = onDelete,
  onUpdate = onUpdate
)

private fun bookToPublisher(
  onDelete: ForeignKeyAction = NO_ACTION,
  onUpdate: ForeignKeyAction = NO_ACTION
) = GeneratedForeignKey(
  table = "book",
  columns = arrayOf("author"),
  referencedTable = "publisher",
  referencedColumns = arrayOf("id"),
  onDelete = onDelete,
  onUpdate = onUpdate
)

private fun library(foreignKeys: List<GeneratedForeignKey>): Array<String> {
  fun constraints(table: String) = foreignKeys
    .filter { it.table == table }
    .joinToString(separator = "") { foreignKey ->
      ", FOREIGN KEY (${foreignKey.columns.joinToString()}) REFERENCES ${foreignKey.referencedTable}" +
          "(${foreignKey.referencedColumns.joinToString()}) ON DELETE ${foreignKey.onDelete.sql} " +
          "ON UPDATE ${foreignKey.onUpdate.sql}"
    }
  return arrayOf(
    "CREATE TABLE publisher (id INTEGER PRIMARY KEY, name TEXT UNIQUE)",
    "CREATE TABLE author (id INTEGER PRIMARY KEY, name TEXT NOT NULL, publisher INTEGER UNIQUE" +
        "${constraints("author")})",
    "CREATE TABLE book (id INTEGER PRIMARY KEY, title TEXT NOT NULL, author INTEGER${constraints("book")})",
    "CREATE TABLE series (id INTEGER PRIMARY KEY, name TEXT)",
    "INSERT INTO publisher VALUES (1, 'Tor'), (3, 'Ace')",
    "INSERT INTO author VALUES (1, 'Ada', 1)",
    "INSERT INTO book VALUES (1, 'Dune', 1)"
  )
}

private val ForeignKeyAction.sql get() = name.replace('_', ' ')
