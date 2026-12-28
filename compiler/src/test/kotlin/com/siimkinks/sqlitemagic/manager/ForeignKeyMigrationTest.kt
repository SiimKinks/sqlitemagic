package com.siimkinks.sqlitemagic.manager

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

internal class ForeignKeyMigrationTest {
  private val authors = "authors" to listOf("id INTEGER PRIMARY KEY")

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = ["NO ACTION", "RESTRICT", "SET NULL", "SET DEFAULT", "CASCADE"])
  fun `a new foreign key keeps rows whose reference can be cleared`(action: String) {
    val references = "REFERENCES authors(id) ON DELETE $action"
    val change = SchemaChange(
      previous = structure(
        authors,
        "books" to listOf("id INTEGER PRIMARY KEY", "author INTEGER", "editor INTEGER NOT NULL")
      ),
      current = structure(
        authors,
        "books" to listOf(
          "id INTEGER PRIMARY KEY",
          "author INTEGER $references",
          "editor INTEGER NOT NULL $references"
        )
      )
    )

    val books = change.migrate(
      rows = listOf(
        "INSERT INTO authors VALUES (1)",
        "INSERT INTO books VALUES (1, 1, 1), (2, 9, 1), (3, 1, 9), (4, NULL, 1)"
      ),
      query = "SELECT id || ':' || IFNULL(author, '') FROM books ORDER BY id"
    )

    val (expectedBooks, authorWarning) = when (action) {
      "CASCADE" -> listOf("1:1", "4:") to
          "Migration deletes rows of books whose foreign key column(s) reference missing rows: author. " +
          "Edit the migration SQL to keep them."
      else -> listOf("1:1", "2:", "4:") to
          "Migration sets author of books to NULL in rows whose foreign key column(s) reference missing rows: " +
          "author. Edit the migration SQL to keep the value."
    }
    assertThat(books to change.plan().warnings).isEqualTo(
      expectedBooks to listOf(
        authorWarning,
        "Migration deletes rows of books whose foreign key column(s) reference missing rows: editor. " +
            "Edit the migration SQL to keep them."
      )
    )
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
    "NO ACTION, 1:1 2:",
    "RESTRICT, 1:1 2:",
    "SET NULL, 1:1 2:",
    "CASCADE, 1:1"
  )
  fun `rows left out of a parent follow through to its dependents`(action: String, expectedReviews: String) {
    val books = listOf("id INTEGER PRIMARY KEY", "author INTEGER NOT NULL REFERENCES authors(id) ON DELETE $action")
    val reviews = listOf("id INTEGER PRIMARY KEY", "book INTEGER REFERENCES books(id) ON DELETE $action")
    val change = SchemaChange(
      previous = structure(
        "authors" to listOf("id INTEGER PRIMARY KEY", "name TEXT"),
        "books" to books,
        "reviews" to reviews
      ),
      current = structure(
        "authors" to listOf("id INTEGER PRIMARY KEY", "name TEXT NOT NULL"),
        "books" to books,
        "reviews" to reviews
      )
    )

    val reviewRows = change.migrate(
      rows = listOf(
        "INSERT INTO authors VALUES (1, 'one'), (2, NULL)",
        "INSERT INTO books VALUES (1, 1), (2, 2)",
        "INSERT INTO reviews VALUES (1, 1), (2, 2)"
      ),
      query = "SELECT id || ':' || IFNULL(book, '') FROM reviews ORDER BY id"
    )

    val effect = when (action) {
      "CASCADE" -> "deletes their dependent rows in books, reviews"
      else -> "deletes their dependent rows in books and clears the references to them in reviews"
    }
    assertThat(reviewRows to change.plan().warnings).isEqualTo(
      expectedReviews.split(' ') to listOf(
        "Migration deletes rows of authors whose NOT NULL column(s) without a default hold NULL: name; " +
            "this also $effect. Edit the migration SQL to keep them."
      )
    )
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
    "NO ACTION, 1: 3: 5:3",
    "RESTRICT, 1: 3: 5:3",
    "SET NULL, 1: 3: 5:3",
    "CASCADE, 1:"
  )
  fun `a table that references itself loses only the rows it must`(action: String, expected: String) {
    val change = SchemaChange(
      previous = structure(
        authors,
        "nodes" to listOf(
          "id INTEGER PRIMARY KEY",
          "parent INTEGER REFERENCES nodes(id) ON DELETE $action",
          "author INTEGER NOT NULL"
        )
      ),
      current = structure(
        authors,
        "nodes" to listOf(
          "id INTEGER PRIMARY KEY",
          "parent INTEGER REFERENCES nodes(id) ON DELETE $action",
          "author INTEGER NOT NULL REFERENCES authors(id) ON DELETE $action"
        )
      )
    )

    assertThat(
      change.migrate(
        rows = listOf(
          "INSERT INTO authors VALUES (1)",
          "INSERT INTO nodes VALUES (1, NULL, 1), (2, 1, 9), (3, 2, 1), (4, 9, 9), (5, 3, 1)"
        ),
        query = "SELECT id || ':' || IFNULL(parent, '') FROM nodes ORDER BY id"
      )
    ).isEqualTo(expected.split(' '))
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = ["RESTRICT", "SET NULL", "SET DEFAULT"])
  fun `an old table is dropped after its required references to itself point to their own rows`(action: String) {
    val nodes = listOf("id INTEGER PRIMARY KEY", "root INTEGER NOT NULL REFERENCES nodes(id) ON DELETE $action")
    val change = SchemaChange(
      previous = structure("nodes" to nodes + "old TEXT"),
      current = structure("nodes" to nodes)
    )

    val rows = change.migrate(
      rows = listOf("INSERT INTO nodes VALUES (1, 1, 'a'), (2, 1, 'b')"),
      query = "SELECT id || ':' || root FROM nodes ORDER BY id"
    )
    val updates = change
      .plan()
      .statements
      .filter { it.startsWith("UPDATE") }

    assertThat(rows to updates).isEqualTo(
      listOf("1:1", "2:1") to listOf("""UPDATE "nodes_" SET "root" = "id" WHERE "root" <> "id"""")
    )
  }

  @Test
  fun `left out rows do not count for a new unique constraint`() {
    val id = "id INTEGER PRIMARY KEY"
    val reference = "REFERENCES accounts(id) ON DELETE CASCADE"
    val accounts = "accounts" to listOf(id, "email TEXT")
    val requiredAccounts = "accounts" to listOf(id, "email TEXT NOT NULL")
    val accountRows = "INSERT INTO accounts VALUES (1, 'one'), (2, NULL)"
    val cases = mapOf(
      "reference" to (
          SchemaChange(
            previous = structure(accounts, "tokens" to listOf(id, "account INTEGER $reference", "code TEXT")),
            current = structure(
              requiredAccounts,
              "tokens" to listOf(id, "account INTEGER $reference", "code TEXT UNIQUE")
            )
          ) to listOf(accountRows, "INSERT INTO tokens VALUES (1, 1, 'code'), (2, 2, 'code')")
          ),
      "reference with a new default" to (
          SchemaChange(
            previous = structure(accounts, "tokens" to listOf(id, "account INTEGER $reference", "code TEXT")),
            current = structure(
              requiredAccounts,
              "tokens" to listOf(id, "account INTEGER NOT NULL DEFAULT 2 $reference", "code TEXT UNIQUE")
            )
          ) to listOf(accountRows, "INSERT INTO tokens VALUES (1, 1, 'code'), (2, NULL, 'code')")
          ),
      "chain of references to the same table" to (
          SchemaChange(
            previous = structure(
              "tokens" to listOf(id, "parent INTEGER REFERENCES tokens(id) ON DELETE CASCADE", "code TEXT", "kind TEXT")
            ),
            current = structure(
              "tokens" to listOf(
                id,
                "parent INTEGER REFERENCES tokens(id) ON DELETE CASCADE",
                "code TEXT UNIQUE",
                "kind TEXT NOT NULL"
              )
            )
          ) to listOf(
            "INSERT INTO tokens VALUES (1, NULL, 'code', 'kind'), (2, NULL, 'other', NULL)",
            "WITH RECURSIVE ids (id) AS (SELECT 3 UNION ALL SELECT id + 1 FROM ids WHERE id < 3000) " +
                "INSERT INTO tokens SELECT id, id - 1, 'code', 'kind' FROM ids"
          )
          ),
      "reference to the same table with a new default" to (
          SchemaChange(
            previous = structure(
              "tokens" to listOf(id, "parent INTEGER REFERENCES tokens(id) ON DELETE CASCADE", "code TEXT")
            ),
            current = structure(
              "tokens" to listOf(
                id,
                "parent INTEGER NOT NULL DEFAULT 9 REFERENCES tokens(id) ON DELETE CASCADE",
                "code TEXT UNIQUE"
              )
            )
          ) to listOf("INSERT INTO tokens VALUES (1, 1, 'code'), (2, NULL, 'other'), (3, 2, 'code')")
          )
    )

    assertThat(
      cases.mapValues { (_, case) ->
        val (change, rows) = case
        change.migrate(
          rows = rows,
          query = "SELECT id FROM tokens"
        )
      }
    ).isEqualTo(cases.mapValues { listOf("1") })
  }

  @Test
  fun `a self reference to a key that becomes unique keeps rows with a remaining parent`() {
    val rows = listOf("id INTEGER PRIMARY KEY", "parent TEXT")

    assertThat(
      SchemaChange(
        previous = structure("nodes" to rows + "code TEXT"),
        current = structure(
          "nodes" to listOf(
            "id INTEGER PRIMARY KEY",
            "parent TEXT REFERENCES nodes(code) ON DELETE CASCADE",
            "code TEXT UNIQUE"
          )
        )
      ).migrate(
        rows = listOf("INSERT INTO nodes VALUES (1, 'z', 'a'), (2, NULL, 'b'), (3, 'b', 'c'), (4, 'a', 'd')"),
        query = "SELECT id FROM nodes"
      )
    ).containsExactly("2", "3")
  }

  @Test
  fun `references to deleted rows are cleared before SQLite can apply their action`() {
    val key = index(
      name = "nodes_key",
      tableName = "nodes",
      columns = "tenant, id"
    )
    val results = listOf("RESTRICT", "SET NULL", "SET DEFAULT").associateWith { action ->
      fun nodes(author: String) = structure(
        authors,
        "nodes" to listOf(
          "id INTEGER PRIMARY KEY",
          "tenant INTEGER NOT NULL",
          "parent INTEGER DEFAULT 1",
          author,
          "FOREIGN KEY (tenant, parent) REFERENCES nodes(tenant, id) ON DELETE $action"
        ),
        indexes = listOf(key)
      )
      SchemaChange(
        previous = nodes("author INTEGER"),
        current = nodes("author INTEGER REFERENCES authors(id) ON DELETE CASCADE")
      ).migrate(
        rows = listOf(
          "INSERT INTO authors VALUES (1)",
          "INSERT INTO nodes (id, tenant, parent, author) VALUES (1, 1, NULL, 1), (2, 1, 1, 9), (3, 1, 2, 1)"
        ),
        query = "SELECT id || ':' || IFNULL(parent, '') FROM nodes ORDER BY id"
      )
    }

    assertThat(results).isEqualTo(results.mapValues { listOf("1:", "3:") })
  }

  @ParameterizedTest(name = "{0}, albums first: {1}")
  @CsvSource(
    "NO ACTION, true",
    "NO ACTION, false",
    "RESTRICT, true",
    "RESTRICT, false",
    "SET NULL, true",
    "SET NULL, false",
    "CASCADE, true",
    "CASCADE, false"
  )
  fun `tables that reference each other keep their valid references`(action: String, albumsFirst: Boolean) {
    fun tables(owner: String): DatabaseStructure {
      val albums = "albums" to listOf(
        "id INTEGER PRIMARY KEY",
        "cover INTEGER REFERENCES photos(id) ON DELETE $action",
        owner
      )
      val photos = "photos" to
          listOf("id INTEGER PRIMARY KEY", "album INTEGER NOT NULL REFERENCES albums(id) ON DELETE $action")
      return when {
        albumsFirst -> structure(authors, albums, photos)
        else -> structure(photos, albums, authors)
      }
    }

    val previous = tables(owner = "owner INTEGER")
    val rows = listOf(
      "INSERT INTO authors VALUES (1)",
      "INSERT INTO albums VALUES (1, 1, 1), (2, 2, 9), (3, NULL, 1)",
      "INSERT INTO photos VALUES (1, 1), (2, 2), (3, 7)"
    )

    assertThat(
      listOf(
        SchemaChange(
          previous = previous,
          current = tables(owner = "owner INTEGER NOT NULL REFERENCES authors(id)")
        ).migrate(
          rows = rows,
          query = "SELECT id || ':' || IFNULL(cover, '') FROM albums UNION ALL SELECT id || '-' || album FROM photos"
        ),
        SchemaChange(
          previous = previous,
          current = structure(authors)
        ).migrate(
          rows = rows,
          query = "SELECT id FROM authors"
        )
      )
    ).isEqualTo(listOf(listOf("1:1", "3:", "1-1"), listOf("1")))
  }

  @Test
  fun `a foreign key of several columns compares them together and keeps the required ones`() {
    val task = listOf("id INTEGER PRIMARY KEY", "tenant INTEGER NOT NULL", "project INTEGER")
    val projects = "projects" to listOf("id INTEGER PRIMARY KEY", "tenant INTEGER NOT NULL")
    val projectKey = index(
      name = "projects_key",
      tableName = "projects",
      columns = "tenant, id"
    )

    val results = listOf("NO ACTION", "CASCADE").associateWith { action ->
      SchemaChange(
        previous = structure(projects, "tasks" to task),
        current = structure(
          projects,
          "tasks" to task + "FOREIGN KEY (project, tenant) REFERENCES projects(id, tenant) ON DELETE $action",
          indexes = listOf(projectKey)
        )
      ).migrate(
        rows = listOf(
          "INSERT INTO projects VALUES (1, 1), (2, 2)",
          "INSERT INTO tasks VALUES (1, 1, 1), (2, 1, 2), (3, 5, NULL)"
        ),
        query = "SELECT id || ':' || tenant || ':' || IFNULL(project, '') FROM tasks ORDER BY id"
      )
    }

    assertThat(results).isEqualTo(
      mapOf(
        "NO ACTION" to listOf("1:1:1", "2:1:", "3:5:"),
        "CASCADE" to listOf("1:1:1", "3:5:")
      )
    )
  }

  @Test
  fun `a referenced unique index exists before its rebuilt tables are filled`() {
    val index = index(
      name = "authors_code",
      tableName = "authors",
      columns = "code"
    )
    val books = "books" to listOf("id INTEGER PRIMARY KEY", "author TEXT REFERENCES authors(code) ON DELETE RESTRICT")

    assertThat(
      SchemaChange(
        previous = structure(
          "authors" to listOf("id INTEGER PRIMARY KEY", "code TEXT", "name TEXT"),
          books,
          indexes = listOf(index)
        ),
        current = structure(
          "authors" to listOf("id INTEGER PRIMARY KEY", "code TEXT"),
          books,
          indexes = listOf(index)
        )
      ).migrate(
        rows = listOf("INSERT INTO authors VALUES (1, 'a', 'one')", "INSERT INTO books VALUES (1, 'a')"),
        query = "SELECT author FROM books UNION ALL SELECT name FROM sqlite_master WHERE type = 'index'"
      )
    ).containsExactly("a", "authors_code")
  }

  @Test
  fun `old tables that reference themselves are emptied without maintaining their indexes`() {
    val parentIndex = index(
      type = "INDEX",
      name = "nodes_parent",
      tableName = "nodes",
      columns = "parent"
    )
    val codeIndex = index(
      name = "nodes_code",
      tableName = "nodes",
      columns = "code"
    )
    val keyIndex = index(
      name = "nodes_id_code",
      tableName = "nodes",
      columns = "id, code"
    )
    val reference = "INTEGER REFERENCES nodes(id) ON DELETE CASCADE"
    val nodes = listOf("id INTEGER PRIMARY KEY", "parent $reference", "root $reference", "code TEXT")
    val codeReference = "FOREIGN KEY (root, parent) REFERENCES nodes(id, code) ON DELETE CASCADE"
    val cases = mapOf(
      "unique index without references" to
          (nodes to listOf(parentIndex, codeIndex)),
      "unique index with references" to
          (nodes + codeReference to listOf(parentIndex, keyIndex))
    )

    assertThat(
      cases.mapValues { (_, case) ->
        val (clauses, indexes) = case
        val change = SchemaChange(
          previous = structure(
            "nodes" to listOf("old TEXT") + clauses,
            indexes = indexes
          ),
          current = structure(
            "nodes" to clauses,
            indexes = indexes
          )
        )
        val indexNames = change.migrate(
          rows = listOf("INSERT INTO nodes VALUES ('old', 1, NULL, NULL, 'a'), ('old', 2, 1, NULL, 'b')"),
          query = "SELECT name FROM sqlite_master WHERE type = 'index' ORDER BY name"
        )
        indexNames to change
          .plan()
          .statements
          .filter { it.startsWith("DROP INDEX") && !it.endsWith("""_"""") || it.startsWith("UPDATE") }
      }
    ).isEqualTo(
      mapOf(
        "unique index without references" to (
            listOf("nodes_code", "nodes_parent") to listOf(
              """DROP INDEX IF EXISTS main."nodes_parent"""",
              """DROP INDEX IF EXISTS main."nodes_code"""",
              """UPDATE "nodes_" SET "parent" = NULL, "root" = NULL """ +
                  """WHERE "parent" IS NOT NULL OR "root" IS NOT NULL"""
            )
            ),
        "unique index with references" to (
            listOf("nodes_id_code", "nodes_parent") to listOf(
              """DROP INDEX IF EXISTS main."nodes_parent"""",
              """UPDATE "nodes_" SET "parent" = NULL, "root" = NULL """ +
                  """WHERE "parent" IS NOT NULL OR "root" IS NOT NULL"""
            )
            )
      )
    )
  }

  @Test
  fun `only a constraint that existing rows satisfy is added without a rebuild`() {
    val books = listOf("id INTEGER PRIMARY KEY", "tenant INTEGER")
    val previous = structure(authors, "books" to books)
    val cases = mapOf(
      "nullable column" to listOf("author INTEGER REFERENCES authors(id) ON DELETE CASCADE"),
      "column with a default" to listOf("author INTEGER DEFAULT 1 REFERENCES authors(id)"),
      "constraint of several columns" to listOf(
        "author INTEGER",
        "FOREIGN KEY (tenant, author) REFERENCES authors(tenant, id)"
      )
    )

    assertThat(
      cases.mapValues { (_, clauses) ->
        planSchemaMigration(
          previous = previous,
          current = structure(authors, "books" to books + clauses)
        ).statements.first()
      }
    ).isEqualTo(
      mapOf(
        "nullable column" to
            """ALTER TABLE "books" ADD COLUMN author INTEGER REFERENCES authors(id) ON DELETE CASCADE""",
        "column with a default" to """ALTER TABLE "books" RENAME TO "books_"""",
        "constraint of several columns" to """ALTER TABLE "books" RENAME TO "books_""""
      )
    )
  }

  private fun index(
    type: String = "UNIQUE INDEX",
    name: String,
    tableName: String,
    columns: String
  ) = IndexStructure(
    name = name,
    indexSql = "CREATE $type IF NOT EXISTS $name ON $tableName ($columns)",
    forTable = tableName
  )

  private fun SchemaChange.migrate(
    rows: List<String>,
    query: String
  ) = migratedDatabase(
    previous = previous,
    current = current,
    rows = rows
  ).use { connection ->
    assertWithMessage("foreign key violations")
      .that(connection.strings("SELECT \"table\" FROM pragma_foreign_key_check"))
      .isEmpty()
    connection.strings(query)
  }
}
