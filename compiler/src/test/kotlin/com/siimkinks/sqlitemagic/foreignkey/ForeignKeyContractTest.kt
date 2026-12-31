package com.siimkinks.sqlitemagic.foreignkey

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.internal.GeneratedForeignKey
import com.siimkinks.sqlitemagic.manager.genClassesManagerProcessingSteps
import com.siimkinks.sqlitemagic.manager.longs
import com.siimkinks.sqlitemagic.manager.strings
import com.siimkinks.sqlitemagic.utils.ProcessorCompilationResult
import com.siimkinks.sqlitemagic.utils.SqliteMagicCompiler
import com.siimkinks.sqlitemagic.utils.SqliteMagicSources.PACKAGE
import com.siimkinks.sqlitemagic.utils.assertCompilationError
import com.siimkinks.sqlitemagic.utils.isOk
import com.tschuchort.compiletesting.SourceFile
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource

internal class ForeignKeyContractTest {
  @Test
  fun `declares every foreign key in the schema`() {
    val tables = LIBRARY.open().use { connection ->
      connection
        .strings("SELECT sql FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'")
        .map { it.removePrefix("CREATE TABLE ") }
    }

    assertThat(tables).containsExactly(
      """"author" ("id" INTEGER PRIMARY KEY AUTOINCREMENT, "name" TEXT NOT NULL UNIQUE)""",
      """"project" ("key" TEXT NOT NULL PRIMARY KEY, "tenant_id" INTEGER NOT NULL, "number" INTEGER NOT NULL)""",
      """"book" ("id" INTEGER PRIMARY KEY AUTOINCREMENT, """ +
          """"author" INTEGER DEFAULT NULL REFERENCES "author"("id") ON DELETE SET NULL ON UPDATE CASCADE, """ +
          """"editor_id" INTEGER NOT NULL REFERENCES "author"("id"), """ +
          """"author_name" TEXT DEFAULT NULL REFERENCES "author"("name") ON UPDATE CASCADE """ +
          """DEFERRABLE INITIALLY DEFERRED, """ +
          """"owner_id" INTEGER NOT NULL DEFAULT 1 REFERENCES "author"("id") ON DELETE SET DEFAULT, """ +
          """"publisher_id" INTEGER NOT NULL UNIQUE DEFAULT 2 REFERENCES "author"("id") ON DELETE RESTRICT)""",
      """"task" ("id" INTEGER PRIMARY KEY AUTOINCREMENT, "tenant_id" INTEGER NOT NULL, """ +
          """"project_number" INTEGER NOT NULL UNIQUE DEFAULT 1, "note" TEXT NOT NULL DEFAULT '', """ +
          """"reviewer_id" INTEGER DEFAULT NULL REFERENCES "author"("id"), """ +
          """FOREIGN KEY ("tenant_id", "project_number") REFERENCES "project"("tenant_id", "number") """ +
          """ON DELETE CASCADE)""",
      """"author_details" ("author_id" INTEGER PRIMARY KEY REFERENCES "author"("id") ON DELETE CASCADE, """ +
          """"bio" TEXT NOT NULL DEFAULT '')""",
      """"event" ("id" INTEGER PRIMARY KEY AUTOINCREMENT, """ +
          """"at_host" INTEGER DEFAULT NULL REFERENCES "author"("id"), """ +
          """"at_guest" INTEGER DEFAULT NULL REFERENCES "author"("id") """ +
          """REFERENCES "author_details"("author_id"))"""
    )
  }

  @Test
  fun `applies the actions`() {
    val results = LIBRARY.open().use { connection ->
      LIBRARY_ROWS.forEach(connection::execSQL)
      listOf(
        "UPDATE author SET id = 13 WHERE id = 3",
        "UPDATE author SET name = 'Ada' WHERE id = 1",
        "DELETE FROM author WHERE id = 13",
        "DELETE FROM project WHERE key = 'a'",
        "DELETE FROM author WHERE id = 4"
      ).forEach(connection::execSQL)
      listOf(
        "SELECT ifnull(author, 'none') || ' ' || author_name || ' ' || owner_id FROM book",
        "SELECT note FROM task",
        "SELECT bio FROM author_details"
      ).map(connection::strings)
    }

    assertThat(results).isEqualTo(
      listOf(
        listOf("none Ada 1"),
        listOf("kept"),
        emptyList()
      )
    )
  }

  @Test
  fun `collects foreign keys with their actions that change rows`() {
    val foreignKeys = buildList {
      LIBRARY.database().collectForeignKeys(this)
    }

    assertThat(foreignKeys.map(GeneratedForeignKey::description)).containsExactly(
      "book(author) -> author(id) SET_NULL CASCADE false",
      "book(editor_id) -> author(id) NO_ACTION NO_ACTION false",
      "book(author_name) -> author(name) NO_ACTION CASCADE true",
      "book(owner_id) -> author(id) SET_DEFAULT NO_ACTION false",
      "book(publisher_id) -> author(id) NO_ACTION NO_ACTION false",
      "task(reviewer_id) -> author(id) NO_ACTION NO_ACTION false",
      "task(tenant_id, project_number) -> project(tenant_id, number) CASCADE NO_ACTION false",
      "author_details(author_id) -> author(id) CASCADE NO_ACTION false",
      "event(at_host) -> author(id) NO_ACTION NO_ACTION false",
      "event(at_guest) -> author(id) NO_ACTION NO_ACTION false",
      "event(at_guest) -> author_details(author_id) NO_ACTION NO_ACTION false"
    )
  }

  @Test
  fun `clears tables that reference each other and themselves`() {
    val compilation = compile(
      """
        @Table
        data class Company(@Id val id: Long? = null, @Unique val name: String)

        @Table
        data class Department(
          @Id val id: Long? = null,
          @Index @ForeignKey(Company::class) val companyId: Long,
          @Index @ForeignKey(Employee::class, onDelete = RESTRICT) val managerId: Long?
        )

        @Table
        data class Employee(
          @Id val id: Long? = null,
          @Index @ForeignKey(Department::class) val departmentId: Long,
          @Index @ForeignKey(Employee::class, onDelete = RESTRICT) val mentorId: Long?
        )

        @Table
        data class Folder(
          @Id val id: Long? = null,
          @Index @ForeignKey(Folder::class, onDelete = RESTRICT) val parentId: Long?
        )

        @Table
        data class Comment(
          @Id val id: Long? = null,
          @Index @ForeignKey(Comment::class, onDelete = SET_NULL) val replyTo: Long?
        )

        @Table
        data class Region(
          @Id(autoIncrement = false) val id: Long,
          @Index @ForeignKey(Region::class, onDelete = RESTRICT) val rootId: Long
        )

        @Table
        data class Revision(
          @Id val id: Long? = null,
          @Unique @Column(defaultValue = "1") @ForeignKey(Revision::class, onDelete = SET_DEFAULT) val previousId: Long?
        )

        @Table
        data class Flight(
          @Id val id: Long? = null,
          @Index @ForeignKey(Flight::class) val returnFlight: Long?,
          @Index @ForeignKey(Ticket::class, deferred = true) val firstTicket: Long
        )

        @Table
        data class Ticket(@Id val id: Long? = null, @Index @ForeignKey(Flight::class) val flight: Long)
      """
    ).isOk()
    val database = compilation.database()

    val (statements, rowCounts) = compilation.open().use { connection ->
      listOf(
        "INSERT INTO company VALUES (1, 'a')",
        "INSERT INTO department VALUES (1, 1, NULL)",
        "INSERT INTO employee VALUES (1, 1, NULL), (2, 1, 1)",
        "UPDATE department SET manager_id = 2",
        "INSERT INTO folder VALUES (1, NULL), (2, 1), (3, 2)",
        "INSERT INTO comment VALUES (1, NULL), (2, 1)",
        "INSERT INTO region VALUES (1, 1), (2, 1)",
        "INSERT INTO revision VALUES (1, NULL), (2, 1), (3, 2)",
        "BEGIN",
        "INSERT INTO flight VALUES (1, NULL, 1), (2, 1, 1)",
        "INSERT INTO ticket VALUES (1, 1)",
        "COMMIT"
      ).forEach(connection::execSQL)
      val statements = mutableListOf<String>()
      val recordingConnection = object : SQLiteConnection by connection {
        override fun prepare(sql: String) = connection
          .prepare(sql)
          .also { statements += sql }
      }
      database.clearData(recordingConnection)
      statements.filter { it.startsWith("UPDATE") } to
          listOf("company", "department", "employee", "folder", "comment", "region", "revision", "flight", "ticket")
            .flatMap { connection.longs("SELECT COUNT(*) FROM $it") }
    }

    assertThat(rowCounts).isEqualTo(List(9) { 0L })
    assertThat(statements).containsExactly(
      """UPDATE main."department" SET "manager_id" = NULL WHERE "manager_id" IS NOT NULL""",
      """UPDATE main."employee" SET "mentor_id" = NULL WHERE "mentor_id" IS NOT NULL""",
      """UPDATE main."folder" SET "parent_id" = NULL WHERE "parent_id" IS NOT NULL""",
      """UPDATE main."comment" SET "reply_to" = NULL WHERE "reply_to" IS NOT NULL""",
      """UPDATE main."region" SET "root_id" = "id" WHERE "root_id" <> "id"""",
      """UPDATE main."revision" SET "previous_id" = NULL WHERE "previous_id" IS NOT NULL""",
      """UPDATE main."flight" SET "return_flight" = NULL WHERE "return_flight" IS NOT NULL"""
    )
  }

  @Test
  fun `warns about unindexed columns and referenced columns that are not unique`() {
    val messages = compile(
      """
        @Table
        @Index("project_number", unique = true)
        data class Project(
          @Id val id: Long,
          @Column(belongsToIndex = "project_number") val tenantId: Long,
          @Column(belongsToIndex = "project_number") val number: Long,
          val code: String
        )

        @Table
        @Index("indexed_task_project")
        @ForeignKey(
          references = Project::class,
          columns = ["tenant_id", "project_number"],
          referencedColumns = ["tenant_id", "number"]
        )
        data class IndexedTask(
          @Id @ForeignKey(Project::class) val id: Long,
          @Column(belongsToIndex = "indexed_task_project") val projectNumber: Long,
          @Column(belongsToIndex = "indexed_task_project") val tenantId: Long,
          @Column(belongsToIndex = "indexed_task_project") val title: String,
          @Unique @ForeignKey(Project::class) val unique: Long
        )

        @Table
        @ForeignKey(
          references = Project::class,
          columns = ["tenant_id", "code"],
          referencedColumns = ["tenant_id", "code"]
        )
        data class Task(
          @Index val tenantId: Long,
          val code: String,
          @Index @ForeignKey(Project::class, referencedColumns = ["code"]) val projectCode: String,
          @ForeignKey(Project::class) val project: Long
        )
      """
    )
      .isOk()
      .messages

    assertThat(
      Regex("@ForeignKey of .*")
        .findAll(messages)
        .map { it.value.trim() }
        .toList()
    ).containsExactly(
      """@ForeignKey of Task.project has no index, so every row deleted from "project" reads the whole "task" """ +
          "table. Add @Index to Task.project",
      """@ForeignKey of Task (tenant_id, code) has no index, so every row deleted from "project", and every entity """ +
          """update of one, reads the whole "task" table. Add an @Index that starts with these columns""",
      "@ForeignKey of Task.projectCode references Project (code), which is not unique, so writes fail with " +
          """"foreign key mismatch". Add @Unique to Project.code""",
      "@ForeignKey of Task (tenant_id, code) references Project (tenant_id, code), which is not unique, so writes " +
          """fail with "foreign key mismatch". Add a unique @Index of exactly these columns to Project"""
    )
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidForeignKeys")
  fun `rejects invalid foreign keys`(
    error: String,
    location: String,
    source: String
  ) {
    compile(
      """
        @Table
        data class Author(@Id val id: Long, @Unique val name: String)

        @Table
        data class Tag(@Unique val name: String)

        $source
      """
    ).assertCompilationError(error, location)
  }

  private companion object {
    val LIBRARY by lazy {
      compile(
        """
          @Table
          data class Author(@Id val id: Long? = null, @Unique val name: String)

          typealias Writer = Author

          @Table
          @Index("project_number", unique = true)
          data class Project(
            @Id val key: String,
            @Column(belongsToIndex = "project_number") val tenantId: Long,
            @Column(belongsToIndex = "project_number") val number: Long
          )

          @Table
          data class Book(
            @Id val id: Long? = null,
            @ForeignKey(onDelete = SET_NULL, onUpdate = CASCADE) val author: Author?,
            @ForeignKey(Writer::class) val editorId: Long,
            @ForeignKey(Author::class, referencedColumns = ["NAME"], onUpdate = CASCADE, deferred = true)
            val authorName: String?,
            @Column(defaultValue = "1") @ForeignKey(Author::class, onDelete = SET_DEFAULT) val ownerId: Long,
            @Unique @Column(defaultValue = "2") @ForeignKey(Author::class, onDelete = RESTRICT) val publisherId: Long
          )

          @Table(persistAll = false)
          @ForeignKey(
            references = Project::class,
            columns = ["tenant_id", "PROJECT_NUMBER"],
            referencedColumns = ["tenant_id", "number"],
            onDelete = CASCADE
          )
          data class Task(
            @Id val id: Long? = null,
            @Column val tenantId: Long,
            @Unique @Column(defaultValue = "1") val projectNumber: Long,
            @Column val note: String,
            @ForeignKey(Author::class) val reviewerId: Long?
          )

          @Table(persistAll = false)
          data class AuthorDetails(
            @Id @ForeignKey(Author::class, onDelete = CASCADE) val authorId: Long,
            @Column val bio: String
          )

          data class Participants(
            @ForeignKey(Author::class) val host: Long,
            @ForeignKey(Author::class) @ForeignKey(AuthorDetails::class) val guest: Long
          )

          @Table
          data class Event(@Id val id: Long? = null, @Embedded(prefix = "at_") val participants: Participants?)
        """
      ).isOk()
    }

    val LIBRARY_ROWS = listOf(
      "INSERT INTO author VALUES (1, 'Ann'), (2, 'Bob'), (3, 'Cid'), (4, 'Dee')",
      "INSERT INTO author_details VALUES (4, 'gone')",
      "INSERT INTO project VALUES ('a', 1, 1), ('b', 1, 2)",
      "INSERT INTO task VALUES (1, 1, 1, 'gone', NULL), (2, 1, 2, 'kept', 1)",
      "INSERT INTO book VALUES (1, 3, 1, 'Ann', 4, 2)"
    )

    @JvmStatic
    fun invalidForeignKeys(): List<Arguments> {
      fun property(annotation: String, type: String = "Long") =
        "@Table data class Book(@Id val id: Long, $annotation val author: $type)"

      fun table(arguments: String) =
        "@Table @ForeignKey($arguments) data class Book(@Id val id: Long, val first: Long, val second: String)"

      return listOf(
        arguments(
          "@ForeignKey needs the referenced table, such as @ForeignKey(Author::class)",
          "Book.author",
          property("@ForeignKey")
        ),
        arguments(
          "@ForeignKey must reference a @Table of the same module",
          "Book.author; kotlin.String",
          property("@ForeignKey(String::class)")
        ),
        arguments(
          "@ForeignKey needs referencedColumns, because the referenced table has no @Id",
          "Book.author; Tag",
          property("@ForeignKey(Tag::class)")
        ),
        arguments(
          "@ForeignKey refers to 'title', which is not a column of Author",
          "Book.author",
          property("""@ForeignKey(Author::class, referencedColumns = ["title"])""")
        ),
        arguments(
          "@ForeignKey of a property references one column",
          "Book.author",
          property("""@ForeignKey(Author::class, referencedColumns = ["id", "name"])""")
        ),
        arguments(
          "@ForeignKey columns are only valid on a @Table class",
          "Book.author",
          property("""@ForeignKey(Author::class, columns = ["author"])""")
        ),
        arguments(
          "@ForeignKey of a relationship always references its @Id; remove references and referencedColumns",
          "Book.author",
          property(
            annotation = "@ForeignKey(Author::class)",
            type = "Author"
          )
        ),
        arguments(
          "@ForeignKey cannot be combined with @IgnoreColumn",
          "Book.author",
          property("@IgnoreColumn @ForeignKey(Author::class)").replace(
            oldValue = "val author: Long",
            newValue = "val author: Long = 0"
          )
        ),
        arguments(
          "@ForeignKey of a @Table class needs at least two columns",
          "Book",
          table("""Author::class, columns = ["first"], referencedColumns = ["id"]""")
        ),
        arguments(
          "@ForeignKey needs as many referencedColumns as columns",
          "Book",
          table("""Author::class, columns = ["first", "second"], referencedColumns = ["id"]""")
        ),
        arguments(
          "@ForeignKey refers to 'third', which is not a column of Book",
          "Book",
          table("""Author::class, columns = ["first", "third"], referencedColumns = ["id", "name"]""")
        ),
        arguments(
          "@ForeignKey cannot connect a temporary and a persistent table",
          "Book.author; Author",
          property("@ForeignKey(Author::class)").replace(
            oldValue = "@Table",
            newValue = "@Table(options = [TEMPORARY])"
          )
        ),
        arguments(
          "@ForeignKey is only valid on a @Table",
          "Book",
          table("""Author::class, columns = ["id", "second"], referencedColumns = ["id", "name"]""").replace(
            oldValue = "@Table",
            newValue = ""
          )
        )
      )
    }

    fun compile(@Language("kotlin") models: String) = SqliteMagicCompiler(::genClassesManagerProcessingSteps).compile(
      SourceFile.kotlin(
        name = "ForeignKeyModels.kt",
        contents = """
          package $PACKAGE

          import com.siimkinks.sqlitemagic.annotation.*
          import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.*
          import com.siimkinks.sqlitemagic.annotation.TableOption.TEMPORARY

          $models
        """
      )
    )

    fun ProcessorCompilationResult.open() = BundledSQLiteDriver()
      .open(":memory:")
      .also { connection ->
        database().run {
          applySchemaPragmas(connection)
          createSchema(connection)
        }
      }
  }
}

private val GeneratedForeignKey.description
  get() = "$table(${columns.joinToString()}) -> $referencedTable(${referencedColumns.joinToString()}) " +
      "$onDelete $onUpdate $isKeySetByEntityUpdates"
