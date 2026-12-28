package com.siimkinks.sqlitemagic.manager

import androidx.sqlite.execSQL
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.utils.quoteSqlIdentifier
import org.junit.jupiter.api.Test

internal class MigrationExecutionTest {
  @Test
  fun `rebuilt tables keep their AUTOINCREMENT counter`() {
    val authors = listOf(
      "id INTEGER PRIMARY KEY AUTOINCREMENT",
      "name TEXT",
      "age INTEGER"
    )
    val books = listOf(
      "id INTEGER PRIMARY KEY AUTOINCREMENT",
      "author INTEGER REFERENCES authors(id) ON DELETE CASCADE"
    )
    val authorRows = listOf(
      "INSERT INTO authors (name) VALUES ('a'), ('b'), ('c')",
      "DELETE FROM authors WHERE id = 3"
    )
    mapOf(
      "rebuilt table" to CounterCase(
        previous = structure("authors" to authors),
        current = structure("authors" to authors.dropLast(1)),
        rows = authorRows,
        nextId = 3 + 1
      ),
      "rebuilt table beside a temporary AUTOINCREMENT table" to CounterCase(
        previous = structure("authors" to authors),
        current = structure("authors" to authors.dropLast(1)),
        rows = authorRows + listOf(
          "CREATE TEMP TABLE scratch (id INTEGER PRIMARY KEY AUTOINCREMENT)",
          "INSERT INTO scratch DEFAULT VALUES"
        ),
        nextId = 3 + 1
      ),
      "rebuilt table without copied rows" to CounterCase(
        previous = structure("authors" to authors),
        current = structure("authors" to authors + "rank INTEGER NOT NULL"),
        rows = authorRows,
        nextId = 3 + 1,
        insert = "INSERT INTO authors (rank) VALUES (1)"
      ),
      "renamed rebuilt table" to CounterCase(
        previous = structure("authors" to authors),
        current = structure("writers" to authors.dropLast(1) + "age INTEGER DEFAULT 0"),
        rows = authorRows,
        nextId = 3 + 1,
        table = "writers"
      ),
      "linked rebuild" to CounterCase(
        previous = structure(
          "authors" to authors,
          "books" to books
        ),
        current = structure(
          "authors" to authors.dropLast(1),
          "books" to books
        ),
        rows = authorRows + listOf(
          "INSERT INTO books (author) VALUES (1), (2), (2)",
          "DELETE FROM books WHERE id = 3"
        ),
        nextId = 3 + 1,
        table = "books"
      ),
      "table that becomes AUTOINCREMENT" to CounterCase(
        previous = structure("authors" to listOf("id INTEGER PRIMARY KEY") + authors.drop(1)),
        current = structure("authors" to authors.dropLast(1)),
        rows = authorRows,
        nextId = 2 + 1
      ),
      "table that stops being AUTOINCREMENT" to CounterCase(
        previous = structure("authors" to authors),
        current = structure("authors" to listOf("id INTEGER PRIMARY KEY", "name TEXT")),
        rows = authorRows,
        nextId = 2 + 1
      ),
      "rebuilt table named with a keyword" to CounterCase(
        previous = structure("order" to authors),
        current = structure("order" to authors.dropLast(1)),
        rows = listOf(
          """INSERT INTO "order" (name) VALUES ('a'), ('b'), ('c')""",
          """DELETE FROM "order" WHERE id = 3"""
        ),
        nextId = 3 + 1,
        table = "order"
      ),
      "table without AUTOINCREMENT" to CounterCase(
        previous = structure("authors" to listOf("id INTEGER PRIMARY KEY") + authors.drop(1)),
        current = structure("authors" to listOf("id INTEGER PRIMARY KEY", "name TEXT")),
        rows = authorRows,
        nextId = 2 + 1
      )
    ).forEach { (label, case) ->
      migratedDatabase(
        previous = case.previous,
        current = case.current,
        rows = case.rows
      ).use { connection ->
        connection.execSQL(case.insert ?: "INSERT INTO ${quoteSqlIdentifier(case.table)} DEFAULT VALUES")

        assertWithMessage(label)
          .that(connection.longs("SELECT MAX(id) FROM ${quoteSqlIdentifier(case.table)}"))
          .containsExactly(case.nextId.toLong())
      }
    }
  }

  @Test
  fun `a new table between rebuilt tables keeps its reference to the rebuilt parent`() {
    val current = structure(
      "sections" to listOf("id INTEGER PRIMARY KEY", "title TEXT NOT NULL DEFAULT ''"),
      "categories" to listOf(
        "id INTEGER PRIMARY KEY",
        "section INTEGER REFERENCES sections(id) ON DELETE CASCADE"
      ),
      "books" to listOf(
        "id INTEGER PRIMARY KEY",
        "category INTEGER REFERENCES categories(id) ON DELETE CASCADE"
      )
    )

    migratedDatabase(
      previous = structure(
        "sections" to listOf("id INTEGER PRIMARY KEY", "title TEXT"),
        "books" to listOf("id INTEGER PRIMARY KEY")
      ),
      current = current,
      rows = listOf(
        "INSERT INTO sections (id) VALUES (1)",
        "INSERT INTO books (id) VALUES (1)"
      )
    ).use { connection ->
      connection.execSQL("INSERT INTO categories (id, section) VALUES (1, 1)")
      connection.execSQL("UPDATE books SET category = 1")
      connection.execSQL("DELETE FROM sections")
      assertThat(
        listOf(
          connection.longs("SELECT COUNT(*) FROM categories"),
          connection.longs("SELECT COUNT(*) FROM books")
        )
      ).isEqualTo(listOf(listOf(0L), listOf(0L)))
    }
  }

  @Test
  fun `deletes rows whose new cascading reference points to a missing row`() {
    val previous = structure(
      "authors" to listOf("id INTEGER PRIMARY KEY", "name TEXT"),
      "books" to listOf("id INTEGER PRIMARY KEY", "author INTEGER", "title TEXT")
    )
    val current = structure(
      "authors" to listOf("id INTEGER PRIMARY KEY", "name TEXT"),
      "books" to listOf(
        "id INTEGER PRIMARY KEY",
        "author INTEGER REFERENCES authors(id) ON DELETE CASCADE",
        "title TEXT"
      )
    )

    migratedDatabase(
      previous = previous,
      current = current,
      rows = listOf(
        "INSERT INTO authors (id) VALUES (1)",
        "INSERT INTO books (id, author) VALUES (1, 1), (2, 2), (3, NULL)"
      )
    ).use { connection ->
      assertThat(connection.longs("SELECT id FROM books ORDER BY id"))
        .containsExactly(1L, 3L)
        .inOrder()
    }
    assertThat(
      planSchemaMigration(
        previous = previous,
        current = current
      ).warnings
    ).containsExactly(
      "Migration deletes rows of books whose ON DELETE CASCADE column(s) reference missing rows: author. " +
          "Edit the migration SQL to keep them."
    )
  }

  @Test
  fun `deletes rows whose new cascading reference to a table named with a keyword points to a missing row`() {
    migratedDatabase(
      previous = structure(
        "order" to listOf("id INTEGER PRIMARY KEY"),
        "select" to listOf("id INTEGER PRIMARY KEY", """"order" INTEGER""", "title TEXT")
      ),
      current = structure(
        "order" to listOf("id INTEGER PRIMARY KEY"),
        "select" to listOf(
          "id INTEGER PRIMARY KEY",
          """"order" INTEGER REFERENCES "order"("id") ON DELETE CASCADE""",
          "title TEXT"
        )
      ),
      rows = listOf(
        """INSERT INTO "order" (id) VALUES (1)""",
        """INSERT INTO "select" (id, "order") VALUES (1, 1), (2, 2), (3, NULL)"""
      )
    ).use { connection ->
      assertThat(connection.longs("""SELECT id FROM "select" ORDER BY id"""))
        .containsExactly(1L, 3L)
        .inOrder()
    }
  }

  @Test
  fun `deletes rows whose NULL cascading reference becomes a default that points to a missing row`() {
    val previous = structure(
      "authors" to listOf("id INTEGER PRIMARY KEY"),
      "books" to listOf("id INTEGER PRIMARY KEY", "author INTEGER REFERENCES authors(id) ON DELETE CASCADE")
    )
    val current = structure(
      "authors" to listOf("id INTEGER PRIMARY KEY"),
      "books" to listOf(
        "id INTEGER PRIMARY KEY",
        "author INTEGER NOT NULL DEFAULT 9 REFERENCES authors(id) ON DELETE CASCADE"
      )
    )

    migratedDatabase(
      previous = previous,
      current = current,
      rows = listOf(
        "INSERT INTO authors (id) VALUES (1)",
        "INSERT INTO books (id, author) VALUES (1, 1), (2, NULL)"
      )
    ).use { connection ->
      assertThat(connection.longs("SELECT id FROM books ORDER BY id")).containsExactly(1L)
    }
    assertThat(
      planSchemaMigration(
        previous = previous,
        current = current
      ).warnings
    ).containsExactly(
      "Migration deletes rows of books whose NULL in NOT NULL ON DELETE CASCADE column(s) becomes a default that " +
          "references a missing row: author. Edit the migration SQL to keep them."
    )
  }

  @Test
  fun `keeps only rows whose every cascading reference points to an existing row`() {
    migratedDatabase(
      previous = structure(
        "authors" to listOf("id INTEGER PRIMARY KEY"),
        "books" to listOf("id INTEGER PRIMARY KEY", "author INTEGER", "editor INTEGER")
      ),
      current = structure(
        "authors" to listOf("id INTEGER PRIMARY KEY"),
        "books" to listOf(
          "id INTEGER PRIMARY KEY",
          "author INTEGER REFERENCES authors(id) ON DELETE CASCADE",
          "editor INTEGER REFERENCES authors(id) ON DELETE CASCADE"
        )
      ),
      rows = listOf(
        "INSERT INTO authors (id) VALUES (1)",
        "INSERT INTO books (id, author, editor) VALUES (1, 1, 1), (2, 1, 9), (3, 9, 1), (4, NULL, NULL)"
      )
    ).use { connection ->
      assertThat(connection.longs("SELECT id FROM books ORDER BY id"))
        .containsExactly(1L, 4L)
        .inOrder()
    }
  }

  @Test
  fun `deletes cascade dependents of rows deleted for a new cascading reference`() {
    val books = listOf("id INTEGER PRIMARY KEY", "author INTEGER")
    val reviews = listOf(
      "id INTEGER PRIMARY KEY",
      "book INTEGER REFERENCES books(id) ON DELETE CASCADE",
      "stars INTEGER"
    )
    val previous = structure(
      "authors" to listOf("id INTEGER PRIMARY KEY"),
      "books" to books,
      "reviews" to reviews
    )
    val current = structure(
      "authors" to listOf("id INTEGER PRIMARY KEY"),
      "books" to listOf("id INTEGER PRIMARY KEY", "author INTEGER REFERENCES authors(id) ON DELETE CASCADE"),
      "reviews" to reviews.dropLast(1)
    )

    migratedDatabase(
      previous = previous,
      current = current,
      rows = listOf(
        "INSERT INTO authors (id) VALUES (1)",
        "INSERT INTO books (id, author) VALUES (1, 1), (2, 2)",
        "INSERT INTO reviews (id, book) VALUES (1, 1), (2, 2), (3, NULL)"
      )
    ).use { connection ->
      assertThat(connection.longs("SELECT id FROM books ORDER BY id")).containsExactly(1L)
      assertThat(connection.longs("SELECT id FROM reviews ORDER BY id"))
        .containsExactly(1L, 3L)
        .inOrder()
    }
    assertThat(
      planSchemaMigration(
        previous = previous,
        current = current
      ).warnings
    ).containsExactly(
      "Migration deletes rows of books whose ON DELETE CASCADE column(s) reference missing rows: author; " +
          "ON DELETE CASCADE also deletes their dependent rows in reviews. Edit the migration SQL to keep them.",
      "Migration drops column(s) of reviews with their data: stars. Edit the migration SQL to keep it."
    )
  }

  @Test
  fun `rebuilds keep valid rows whatever order cascading references point in`() {
    val categories = listOf(
      "id INTEGER PRIMARY KEY",
      "parent INTEGER REFERENCES categories(id) ON DELETE CASCADE",
      "name TEXT"
    )
    val categoryRows = listOf("INSERT INTO categories (id, parent) VALUES (1, NULL), (2, 1), (3, 2)")
    val comments = listOf(
      "id INTEGER PRIMARY KEY",
      "post INTEGER REFERENCES posts(id) ON DELETE CASCADE"
    )
    val posts = listOf("id INTEGER PRIMARY KEY", "title TEXT")
    val folders = listOf(
      "id INTEGER PRIMARY KEY",
      "parent INTEGER REFERENCES folders(id) ON DELETE CASCADE",
      "cover INTEGER REFERENCES files(id) ON DELETE CASCADE"
    )
    val commentRows = listOf(
      "INSERT INTO posts (id) VALUES (1), (2)",
      "INSERT INTO comments (id, post) VALUES (1, 1), (2, 2), (3, NULL)"
    )
    mapOf(
      "self reference gained" to ReferenceCase(
        previous = structure("categories" to listOf("id INTEGER PRIMARY KEY", "parent INTEGER", "name TEXT")),
        current = structure("categories" to categories),
        rows = listOf("INSERT INTO categories (id, parent) VALUES (1, NULL), (2, 1), (3, 2), (4, 9), (5, 4)"),
        ids = mapOf("categories" to listOf(1L, 2L, 3L))
      ),
      "self reference rebuilt for NOT NULL" to ReferenceCase(
        previous = structure("categories" to categories),
        current = structure("categories" to categories.dropLast(1) + "name TEXT NOT NULL DEFAULT ''"),
        rows = categoryRows,
        ids = mapOf("categories" to listOf(1L, 2L, 3L))
      ),
      "self reference dropping a column" to ReferenceCase(
        previous = structure("categories" to categories + "note TEXT"),
        current = structure("categories" to categories),
        rows = categoryRows,
        ids = mapOf("categories" to listOf(1L, 2L, 3L))
      ),
      "child declared before its parent that drops a column" to ReferenceCase(
        previous = structure(
          "comments" to comments,
          "posts" to posts + "note TEXT"
        ),
        current = structure(
          "comments" to comments,
          "posts" to posts
        ),
        rows = commentRows,
        ids = mapOf(
          "comments" to listOf(1L, 2L, 3L),
          "posts" to listOf(1L, 2L)
        )
      ),
      "child declared before its parent, both gaining constraints" to ReferenceCase(
        previous = structure(
          "comments" to listOf("id INTEGER PRIMARY KEY", "post INTEGER"),
          "posts" to posts
        ),
        current = structure(
          "comments" to comments,
          "posts" to listOf("id INTEGER PRIMARY KEY", "title TEXT NOT NULL DEFAULT ''")
        ),
        rows = commentRows + "INSERT INTO comments (id, post) VALUES (4, 9)",
        ids = mapOf(
          "comments" to listOf(1L, 2L, 3L),
          "posts" to listOf(1L, 2L)
        )
      ),
      "two tables referencing each other" to ReferenceCase(
        previous = structure(
          "authors" to listOf(
            "id INTEGER PRIMARY KEY",
            "favorite INTEGER REFERENCES books(id) ON DELETE CASCADE",
            "note TEXT"
          ),
          "books" to listOf(
            "id INTEGER PRIMARY KEY",
            "author INTEGER REFERENCES authors(id) ON DELETE CASCADE"
          )
        ),
        current = structure(
          "authors" to listOf(
            "id INTEGER PRIMARY KEY",
            "favorite INTEGER REFERENCES books(id) ON DELETE CASCADE"
          ),
          "books" to listOf(
            "id INTEGER PRIMARY KEY",
            "author INTEGER REFERENCES authors(id) ON DELETE CASCADE"
          )
        ),
        rows = listOf(
          "INSERT INTO authors (id) VALUES (1), (2)",
          "INSERT INTO books (id, author) VALUES (1, 1), (2, 2)",
          "UPDATE authors SET favorite = 1 WHERE id = 1"
        ),
        ids = mapOf(
          "authors" to listOf(1L, 2L),
          "books" to listOf(1L, 2L)
        )
      ),
      "two tables gaining references to each other, between a parent and a child" to ReferenceCase(
        previous = structure(
          "reviews" to listOf("id INTEGER PRIMARY KEY", "author INTEGER"),
          "authors" to listOf("id INTEGER PRIMARY KEY", "favorite INTEGER"),
          "books" to listOf("id INTEGER PRIMARY KEY", "author INTEGER", "genre INTEGER"),
          "genres" to listOf("id INTEGER PRIMARY KEY", "note TEXT")
        ),
        current = structure(
          "reviews" to listOf("id INTEGER PRIMARY KEY", "author INTEGER REFERENCES authors(id) ON DELETE CASCADE"),
          "authors" to listOf("id INTEGER PRIMARY KEY", "favorite INTEGER REFERENCES books(id) ON DELETE CASCADE"),
          "books" to listOf(
            "id INTEGER PRIMARY KEY",
            "author INTEGER REFERENCES authors(id) ON DELETE CASCADE",
            "genre INTEGER REFERENCES genres(id) ON DELETE CASCADE"
          ),
          "genres" to listOf("id INTEGER PRIMARY KEY")
        ),
        rows = listOf(
          "INSERT INTO genres (id) VALUES (1)",
          "INSERT INTO books (id, author, genre) VALUES (1, 2, 1), (2, 1, NULL), (3, NULL, 9), (4, 4, 1)",
          "INSERT INTO authors (id, favorite) VALUES (1, 1), (2, 2), (3, 3), (4, NULL), (5, 9)",
          "INSERT INTO reviews (id, author) VALUES (1, 1), (2, 3), (3, 4), (4, 5), (5, NULL)"
        ),
        ids = mapOf(
          "genres" to listOf(1L),
          "books" to listOf(1L, 2L, 4L),
          "authors" to listOf(1L, 2L, 4L),
          "reviews" to listOf(1L, 3L, 5L)
        )
      ),
      "reference that changes direction" to ReferenceCase(
        previous = structure(
          "authors" to listOf("id INTEGER PRIMARY KEY", "favorite INTEGER"),
          "books" to listOf("id INTEGER PRIMARY KEY", "author INTEGER REFERENCES authors(id) ON DELETE CASCADE")
        ),
        current = structure(
          "authors" to listOf("id INTEGER PRIMARY KEY", "favorite INTEGER REFERENCES books(id) ON DELETE CASCADE"),
          "books" to listOf("id INTEGER PRIMARY KEY", "author INTEGER")
        ),
        rows = listOf(
          "INSERT INTO authors (id, favorite) VALUES (1, 2), (2, 1), (3, 9)",
          "INSERT INTO books (id, author) VALUES (1, 1), (2, 2)"
        ),
        ids = mapOf(
          "authors" to listOf(1L, 2L),
          "books" to listOf(1L, 2L)
        )
      ),
      "removed table between a rebuilt parent and a child that drops its reference" to ReferenceCase(
        previous = structure(
          "countries" to listOf("id INTEGER PRIMARY KEY", "note TEXT"),
          "cities" to listOf("id INTEGER PRIMARY KEY", "country INTEGER REFERENCES countries(id) ON DELETE CASCADE"),
          "addresses" to listOf("id INTEGER PRIMARY KEY", "city INTEGER REFERENCES cities(id) ON DELETE CASCADE")
        ),
        current = structure(
          "countries" to listOf("id INTEGER PRIMARY KEY"),
          "addresses" to listOf("id INTEGER PRIMARY KEY")
        ),
        rows = listOf(
          "INSERT INTO countries (id) VALUES (1)",
          "INSERT INTO cities (id, country) VALUES (1, 1)",
          "INSERT INTO addresses (id, city) VALUES (1, 1), (2, NULL)"
        ),
        ids = mapOf(
          "countries" to listOf(1L),
          "addresses" to listOf(1L, 2L)
        )
      ),
      "removed table referencing itself and a rebuilt table" to ReferenceCase(
        previous = structure(
          "shops" to listOf("id INTEGER PRIMARY KEY", "note TEXT"),
          "categories" to listOf(
            "id INTEGER PRIMARY KEY",
            "parent INTEGER REFERENCES categories(id) ON DELETE CASCADE",
            "shop INTEGER REFERENCES shops(id) ON DELETE CASCADE"
          )
        ),
        current = structure("shops" to listOf("id INTEGER PRIMARY KEY")),
        rows = listOf(
          "INSERT INTO shops (id) VALUES (1)",
          "INSERT INTO categories (id, parent, shop) VALUES (1, NULL, 1), (2, 1, 1)"
        ),
        ids = mapOf("shops" to listOf(1L))
      ),
      "two tables referencing each other, the last one dropped also itself" to ReferenceCase(
        previous = structure(
          "files" to listOf(
            "id INTEGER PRIMARY KEY",
            "folder INTEGER REFERENCES folders(id) ON DELETE CASCADE",
            "note TEXT"
          ),
          "folders" to folders
        ),
        current = structure(
          "files" to listOf("id INTEGER PRIMARY KEY", "folder INTEGER REFERENCES folders(id) ON DELETE CASCADE"),
          "folders" to folders
        ),
        rows = listOf(
          "INSERT INTO folders (id, parent, cover) VALUES (1, 2, 1), (2, NULL, NULL)",
          "INSERT INTO files (id, folder) VALUES (1, 1), (2, 2)"
        ),
        ids = mapOf(
          "folders" to listOf(1L, 2L),
          "files" to listOf(1L, 2L)
        )
      ),
      "parent row whose text ID is NULL" to ReferenceCase(
        previous = structure(
          "tags" to listOf("id TEXT PRIMARY KEY"),
          "books" to listOf("id INTEGER PRIMARY KEY", "tag TEXT")
        ),
        current = structure(
          "tags" to listOf("id TEXT PRIMARY KEY"),
          "books" to listOf("id INTEGER PRIMARY KEY", "tag TEXT REFERENCES tags(id) ON DELETE CASCADE")
        ),
        rows = listOf(
          "INSERT INTO tags (id) VALUES (NULL), ('new')",
          "INSERT INTO books (id, tag) VALUES (1, 'new'), (2, 'gone'), (3, NULL)"
        ),
        ids = mapOf("books" to listOf(1L, 3L))
      ),
      "new tables, one referencing the rebuilt table and the other one" to ReferenceCase(
        previous = structure("shops" to listOf("id INTEGER PRIMARY KEY", "category INTEGER")),
        current = structure(
          "shops" to listOf("id INTEGER PRIMARY KEY", "category INTEGER REFERENCES categories(id) ON DELETE CASCADE"),
          "categories" to listOf(
            "id INTEGER PRIMARY KEY",
            "shop INTEGER REFERENCES shops(id) ON DELETE CASCADE",
            "icon INTEGER REFERENCES icons(id) ON DELETE CASCADE"
          ),
          "icons" to listOf("id INTEGER PRIMARY KEY")
        ),
        rows = listOf("INSERT INTO shops (id, category) VALUES (1, NULL), (2, 1)"),
        ids = mapOf(
          "shops" to listOf(1L),
          "categories" to emptyList(),
          "icons" to emptyList()
        )
      )
    ).forEach { (label, case) ->
      migratedDatabase(
        previous = case.previous,
        current = case.current,
        rows = case.rows
      ).use { connection ->
        assertWithMessage(label)
          .that(
            case.ids.keys.associateWith { table ->
              connection.longs("SELECT id FROM ${quoteSqlIdentifier(table)} ORDER BY id")
            }
          )
          .isEqualTo(case.ids)
        assertWithMessage(label)
          .that(connection.longs("SELECT COUNT(*) FROM pragma_foreign_key_check"))
          .containsExactly(0L)
      }
    }
  }

  @Test
  fun `a renamed integer ID keeps its values, so children keep their parents`() {
    val authorRows = listOf(
      "INSERT INTO authors (id, name) VALUES (2, 'two'), (3, 'three')",
      "INSERT INTO books (id, author) VALUES (1, 2), (2, 3)"
    )
    val previousAuthors = listOf("id INTEGER PRIMARY KEY", "name TEXT")
    val books = listOf("id INTEGER PRIMARY KEY", "author INTEGER")

    val results = mapOf(
      "cascading child" to SchemaChange(
        previous = structure(
          "authors" to previousAuthors,
          "books" to listOf("id INTEGER PRIMARY KEY", "author INTEGER REFERENCES authors(id) ON DELETE CASCADE")
        ),
        current = structure(
          "authors" to listOf("author_id INTEGER PRIMARY KEY", "name TEXT"),
          "books" to listOf("id INTEGER PRIMARY KEY", "author INTEGER REFERENCES authors(author_id) ON DELETE CASCADE")
        )
      ),
      "child without a foreign key" to SchemaChange(
        previous = structure("authors" to previousAuthors, "books" to books),
        current = structure(
          "authors" to listOf("author_id INTEGER PRIMARY KEY AUTOINCREMENT", "name TEXT"),
          "books" to books
        )
      ),
      "old ID kept as a plain column" to SchemaChange(
        previous = structure("authors" to previousAuthors, "books" to books),
        current = structure(
          "authors" to listOf("author_id INTEGER PRIMARY KEY", "id INTEGER NOT NULL DEFAULT 0", "name TEXT"),
          "books" to books
        )
      )
    ).mapValues { (_, change) ->
      migratedDatabase(
        previous = change.previous,
        current = change.current,
        rows = authorRows
      ).use { connection ->
        connection.strings(
          "SELECT books.id || ':' || name FROM books JOIN authors ON author = author_id ORDER BY books.id"
        )
      } to change.plan().warnings
    }

    assertThat(results).isEqualTo(
      results.mapValues { listOf("1:two", "2:three") to emptyList<String>() }
    )
  }

  @Test
  fun `a renamed integer ID keeps rows whose other columns are all renamed or missing`() {
    val change = SchemaChange(
      previous = structure(
        "tags" to listOf("id INTEGER PRIMARY KEY"),
        "authors" to listOf("id INTEGER PRIMARY KEY", "name TEXT")
      ),
      current = structure(
        "tags" to listOf("tag_id INTEGER PRIMARY KEY"),
        "authors" to listOf("author_id INTEGER PRIMARY KEY", "title TEXT")
      )
    )

    migratedDatabase(
      previous = change.previous,
      current = change.current,
      rows = listOf("INSERT INTO tags VALUES (2), (3)", "INSERT INTO authors VALUES (4, 'name')")
    ).use { connection ->
      assertThat(connection.longs("SELECT tag_id FROM tags UNION SELECT author_id FROM authors"))
        .containsExactly(2L, 3L, 4L)
    }
    assertThat(change.plan().warnings).containsExactly(
      "Migration drops column(s) of authors with their data: name. Edit the migration SQL to keep it."
    )
  }

  @Test
  fun `a renamed integer ID that gains a cascading reference deletes rows without a parent`() {
    val users = "users" to listOf("id INTEGER PRIMARY KEY", "name TEXT")
    val change = SchemaChange(
      previous = structure(users, "profiles" to listOf("id INTEGER PRIMARY KEY", "bio TEXT")),
      current = structure(
        users,
        "profiles" to listOf("user INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE", "bio TEXT")
      )
    )

    migratedDatabase(
      previous = change.previous,
      current = change.current,
      rows = listOf(
        "INSERT INTO users (id, name) VALUES (2, 'two')",
        "INSERT INTO profiles (id, bio) VALUES (2, 'kept'), (3, 'dangling')"
      )
    ).use { connection ->
      assertThat(connection.strings("SELECT user || ':' || bio FROM profiles")).containsExactly("2:kept")
    }
    assertThat(change.plan().warnings).containsExactly(
      "Migration deletes rows of profiles whose ON DELETE CASCADE column(s) reference missing rows: id. " +
          "Edit the migration SQL to keep them."
    )
  }

  @Test
  fun `a new cascading reference deletes rows whose default has no parent`() {
    val previousBooks = listOf("id INTEGER PRIMARY KEY", "title TEXT")
    val previous = structure("authors" to listOf("id INTEGER PRIMARY KEY"), "books" to previousBooks)

    val results = listOf("INTEGER NOT NULL DEFAULT 5", "INTEGER DEFAULT 5", "INTEGER DEFAULT NULL")
      .associateWith { type ->
        val current = structure(
          "authors" to listOf("id INTEGER PRIMARY KEY"),
          "books" to previousBooks + "author $type REFERENCES authors(id) ON DELETE CASCADE"
        )
        val ids = listOf(5, 6).map { author ->
          migratedDatabase(
            previous = previous,
            current = current,
            rows = listOf("INSERT INTO authors VALUES ($author)", "INSERT INTO books VALUES (1, 'title')")
          ).use { connection -> connection.longs("SELECT id FROM books") }
        }
        ids to planSchemaMigration(
          previous = previous,
          current = current
        ).warnings
      }

    val warnings = listOf(
      "Migration deletes rows of books whose new ON DELETE CASCADE column(s) get a value that references a " +
          "missing row: author. Edit the migration SQL to keep them."
    )
    assertThat(results).isEqualTo(
      mapOf(
        "INTEGER NOT NULL DEFAULT 5" to (listOf(listOf(1L), emptyList()) to warnings),
        "INTEGER DEFAULT 5" to (listOf(listOf(1L), emptyList()) to warnings),
        "INTEGER DEFAULT NULL" to (listOf(listOf(1L), listOf(1L)) to emptyList<String>())
      )
    )
  }

  @Test
  fun `a new integer ID that references another table deletes rows without a parent`() {
    val users = "users" to listOf("id INTEGER PRIMARY KEY")
    val change = SchemaChange(
      previous = structure(users, "profiles" to listOf("bio TEXT")),
      current = structure(
        users,
        "profiles" to listOf("user INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE", "bio TEXT")
      )
    )

    migratedDatabase(
      previous = change.previous,
      current = change.current,
      rows = listOf("INSERT INTO users VALUES (42)", "INSERT INTO profiles VALUES ('bio')")
    ).use { connection ->
      assertThat(connection.longs("SELECT user FROM profiles")).isEmpty()
    }
    assertThat(change.plan().warnings).containsExactly(
      "Migration deletes rows of profiles whose new ON DELETE CASCADE column(s) get a value that references a " +
          "missing row: user. Edit the migration SQL to keep them."
    )
  }

  @Test
  fun `rebuilds a table whose rows reference each other in a long chain`() {
    val categories = listOf("id INTEGER PRIMARY KEY", "parent INTEGER REFERENCES categories(id) ON DELETE CASCADE")

    migratedDatabase(
      previous = structure("categories" to categories + "note TEXT"),
      current = structure("categories" to categories),
      rows = listOf(
        """
        WITH RECURSIVE ids(id) AS (SELECT 1 UNION ALL SELECT id + 1 FROM ids WHERE id < 2000)
        INSERT INTO categories (id, parent) SELECT id, NULLIF(id - 1, 0) FROM ids
        """
      )
    ).use { connection ->
      assertThat(connection.longs("SELECT COUNT(*) FROM categories WHERE parent = id - 1")).containsExactly(1999L)
    }
  }

  @Test
  fun `warns about rows deleted for a gained self reference and their dependents`() {
    val categories = listOf(
      "id INTEGER PRIMARY KEY",
      "parent INTEGER REFERENCES categories(id) ON DELETE CASCADE",
      "name TEXT"
    )

    assertThat(
      mapOf(
        "reference gained" to SchemaChange(
          previous = structure("categories" to listOf("id INTEGER PRIMARY KEY", "parent INTEGER", "name TEXT")),
          current = structure("categories" to categories)
        ),
        "column dropped" to SchemaChange(
          previous = structure("categories" to categories + "note TEXT"),
          current = structure("categories" to categories)
        ),
        "NULL rows deleted" to SchemaChange(
          previous = structure("categories" to categories),
          current = structure("categories" to categories.dropLast(1) + "name TEXT NOT NULL")
        )
      ).mapValues { (_, change) -> change.plan().warnings }
    ).isEqualTo(
      mapOf(
        "reference gained" to listOf(
          "Migration deletes rows of categories whose ON DELETE CASCADE column(s) reference missing rows: parent. " +
              "Edit the migration SQL to keep them."
        ),
        "column dropped" to listOf(
          "Migration drops column(s) of categories with their data: note. Edit the migration SQL to keep it."
        ),
        "NULL rows deleted" to listOf(
          "Migration deletes rows of categories whose NOT NULL column(s) without a default hold NULL: name; " +
              "ON DELETE CASCADE also deletes their dependent rows in categories. Edit the migration SQL to keep them."
        )
      )
    )
  }

  @Test
  fun `names rows that a cascade through a removed table deletes`() {
    val change = SchemaChange(
      previous = structure(
        "countries" to listOf("id INTEGER PRIMARY KEY"),
        "cities" to listOf("id INTEGER PRIMARY KEY", "country INTEGER REFERENCES countries(id) ON DELETE CASCADE"),
        "addresses" to listOf(
          "id INTEGER PRIMARY KEY",
          "street TEXT",
          "city INTEGER REFERENCES cities(id) ON DELETE CASCADE"
        )
      ),
      current = structure(
        "countries" to listOf("id INTEGER PRIMARY KEY", "code TEXT NOT NULL"),
        "addresses" to listOf("id INTEGER PRIMARY KEY", "street TEXT")
      )
    )

    assertThat(change.plan().warnings).containsExactly(
      "Migration deletes all rows of countries because existing rows have no value for its new column(s): code; " +
          "ON DELETE CASCADE also deletes their dependent rows in addresses. Edit the migration SQL to keep them.",
      "Migration drops column(s) of addresses with their data: city. Edit the migration SQL to keep it.",
      "Migration drops table cities with its rows. Edit the migration SQL to keep them."
    )
  }

  @Test
  fun `appending a column to a referenced table alters only that table`() {
    val categories = listOf(
      "id INTEGER PRIMARY KEY",
      "parent INTEGER REFERENCES categories(id) ON DELETE CASCADE"
    )
    val posts = listOf("id INTEGER PRIMARY KEY")
    val comments = listOf(
      "id INTEGER PRIMARY KEY",
      "post INTEGER REFERENCES posts(id) ON DELETE CASCADE"
    )

    assertThat(
      mapOf(
        "self-referencing table" to SchemaChange(
          previous = structure("categories" to categories),
          current = structure("categories" to categories + "note TEXT")
        ),
        "parent table" to SchemaChange(
          previous = structure("comments" to comments, "posts" to posts),
          current = structure("comments" to comments, "posts" to posts + "note TEXT")
        )
      ).mapValues { (_, change) -> change.plan().statements }
    ).isEqualTo(
      mapOf(
        "self-referencing table" to listOf("""ALTER TABLE "categories" ADD COLUMN note TEXT"""),
        "parent table" to listOf("""ALTER TABLE "posts" ADD COLUMN note TEXT""")
      )
    )
  }

  @Test
  fun `rebuilds copy parents first`() {
    val categories = listOf(
      "id INTEGER PRIMARY KEY",
      "parent INTEGER REFERENCES categories(id) ON DELETE CASCADE"
    )
    val comments = listOf(
      "id INTEGER PRIMARY KEY",
      "post INTEGER REFERENCES posts(id) ON DELETE CASCADE"
    )

    assertThat(
      mapOf(
        "child declared before its parent" to SchemaChange(
          previous = structure("comments" to comments, "posts" to listOf("id INTEGER PRIMARY KEY", "note TEXT")),
          current = structure("comments" to comments, "posts" to listOf("id INTEGER PRIMARY KEY"))
        ),
        "self-referencing table" to SchemaChange(
          previous = structure("categories" to categories + "note TEXT"),
          current = structure("categories" to categories)
        )
      ).mapValues { (_, change) -> change.plan().statements }
    ).isEqualTo(
      mapOf(
        "child declared before its parent" to listOf(
          """ALTER TABLE "posts" RENAME TO "posts_"""",
          """ALTER TABLE "comments" RENAME TO "comments_"""",
          """CREATE TABLE IF NOT EXISTS "posts" (id INTEGER PRIMARY KEY)""",
          """CREATE TABLE IF NOT EXISTS "comments" (${comments.joinToString()})""",
          """INSERT INTO "posts" ("id") SELECT "id" FROM "posts_"""",
          """INSERT INTO "comments" ("id","post") SELECT "id","post" FROM "comments_"""",
          """DELETE FROM "comments" WHERE "post" IS NOT NULL AND "post" NOT IN (SELECT "id" FROM "posts")""",
          """DROP TABLE IF EXISTS "comments_"""",
          """DROP TABLE IF EXISTS "posts_""""
        ),
        "self-referencing table" to listOf(
          """ALTER TABLE "categories" RENAME TO "categories_"""",
          """CREATE TABLE IF NOT EXISTS "categories" (${categories.joinToString()})""",
          """CREATE INDEX "categories_parent_" ON "categories" ("parent")""",
          """INSERT INTO "categories" ("id","parent") SELECT "id","parent" FROM "categories_"""",
          """DELETE FROM "categories" WHERE "parent" IS NOT NULL """ +
              """AND "parent" NOT IN (SELECT "id" FROM "categories")""",
          """DROP INDEX IF EXISTS main."categories_parent_"""",
          """UPDATE "categories_" SET "parent" = NULL WHERE "parent" IS NOT NULL""",
          """CREATE INDEX "categories__parent_" ON "categories_" ("parent")""",
          """DROP TABLE IF EXISTS "categories_""""
        )
      )
    )
  }

  @Test
  fun `rebuilt tables own their recreated indexes`() {
    val categories = listOf(
      "id INTEGER PRIMARY KEY",
      "parent INTEGER REFERENCES categories(id) ON DELETE CASCADE"
    )
    val indices = mapOf(
      "categories_parent" to IndexStructure(
        name = "categories_parent",
        indexSql = "CREATE INDEX IF NOT EXISTS main.categories_parent ON categories (parent)",
        forTable = "categories"
      )
    )

    migratedDatabase(
      previous = structure("categories" to categories + "note TEXT").copy(indices = indices),
      current = structure("categories" to categories).copy(indices = indices),
      rows = listOf("INSERT INTO categories (id, parent) VALUES (1, NULL), (2, 1)")
    ).use { connection ->
      assertThat(
        connection.prepare("SELECT tbl_name, name FROM sqlite_master WHERE type = 'index'").use { statement ->
          buildList {
            while (statement.step()) {
              add(statement.getText(0) to statement.getText(1))
            }
          }
        }
      ).containsExactly("categories" to "categories_parent")
    }
  }

  @Test
  fun `rebuilds keep columns named apart only by non-ASCII case`() {
    val previous = structure(
      "books" to listOf("id INTEGER PRIMARY KEY", """"colÄ" TEXT""", """"colä" TEXT""")
    )
    val current = structure(
      "books" to listOf("id INTEGER PRIMARY KEY", """"colÄ" TEXT""", """"colä" TEXT""", """"code" TEXT UNIQUE""")
    )

    migratedDatabase(
      previous = previous,
      current = current,
      rows = listOf("""INSERT INTO books (id, "colÄ", "colä") VALUES (1, 'upper', 'lower')""")
    ).use { connection ->
      assertThat(connection.strings("""SELECT "colÄ" || ',' || "colä" FROM books""")).containsExactly("upper,lower")
    }
    assertThat(
      planSchemaMigration(
        previous = previous,
        current = current
      ).warnings
    ).isEmpty()
  }

  @Test
  fun `evidence with unquoted identifiers migrates only what changed`() {
    val evidence = DatabaseStructure(
      tables = mapOf(
        "books" to migrationTable(
          name = "books",
          columns = listOf(
            column("id INTEGER PRIMARY KEY"),
            column("title TEXT")
          )
        )
      )
    )
    val bookColumns = listOf(""""id" INTEGER PRIMARY KEY""", """"title" TEXT""")
    val cases = mapOf(
      "unchanged table" to structure("books" to bookColumns),
      "added column" to structure("books" to bookColumns + """"note" TEXT"""),
      "renamed table" to structure("writers" to bookColumns)
    )

    assertThat(
      cases.mapValues { (_, current) ->
        planSchemaMigration(
          previous = evidence,
          current = current
        ).statements
      }
    ).isEqualTo(
      mapOf(
        "unchanged table" to emptyList(),
        "added column" to listOf("""ALTER TABLE "books" ADD COLUMN "note" TEXT"""),
        "renamed table" to listOf("""ALTER TABLE "books" RENAME TO "writers"""")
      )
    )
  }

  private fun structure(vararg tables: Pair<String, List<String>>) = DatabaseStructure(
    tables = tables.associate { (name, columns) ->
      name to TableStructure(
        name = name,
        schema = "CREATE TABLE IF NOT EXISTS ${quoteSqlIdentifier(name)} (${columns.joinToString()})",
        columns = columns.map(::column)
      )
    }
  )

  private fun column(schema: String) = ColumnStructure(
    id = "PRIMARY KEY" in schema,
    autoIncrement = "AUTOINCREMENT" in schema,
    name = schema
      .substringBefore(' ')
      .trim('"'),
    onDeleteCascade = "ON DELETE CASCADE" in schema,
    sqlType = schema
      .split(' ')
      .getOrElse(index = 1) { "" },
    schema = schema,
    notNull = "NOT NULL" in schema,
    notNullDefault = schema
      .substringAfter(
        delimiter = " DEFAULT ",
        missingDelimiterValue = ""
      )
      .substringBefore(' ')
      .takeIf { "NOT NULL" in schema && it.isNotEmpty() }
  )

  private data class SchemaChange(
    val previous: DatabaseStructure,
    val current: DatabaseStructure
  ) {
    fun plan() = planSchemaMigration(
      previous = previous,
      current = current
    )
  }

  private data class ReferenceCase(
    val previous: DatabaseStructure,
    val current: DatabaseStructure,
    val rows: List<String>,
    val ids: Map<String, List<Long>>
  )

  private data class CounterCase(
    val previous: DatabaseStructure,
    val current: DatabaseStructure,
    val rows: List<String>,
    val nextId: Int,
    val table: String = "authors",
    val insert: String? = null
  )
}
