package com.siimkinks.sqlitemagic.manager

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.devtools.ksp.processing.Dependencies
import com.siimkinks.sqlitemagic.Environment
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_DB_VERSION
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_VARIANT_DEBUG
import com.siimkinks.sqlitemagic.index.IndexElement
import com.siimkinks.sqlitemagic.internal.EntityIdentityAdapter
import com.siimkinks.sqlitemagic.model.TableElement
import com.siimkinks.sqlitemagic.processing.ProcessingStep
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult
import com.siimkinks.sqlitemagic.processing.ProcessingStepResult.Continue
import com.siimkinks.sqlitemagic.utils.GeneratedSourceStep
import com.siimkinks.sqlitemagic.utils.SqliteMagicCompilation
import com.siimkinks.sqlitemagic.utils.SqliteMagicCompiler
import com.siimkinks.sqlitemagic.utils.SqliteMagicSources.PACKAGE
import com.siimkinks.sqlitemagic.utils.SqliteMagicSources.mainDatabaseWithSubmodule
import com.siimkinks.sqlitemagic.utils.assertCompilationError
import com.siimkinks.sqlitemagic.utils.assertContains
import com.siimkinks.sqlitemagic.utils.assertContainsInOrder
import com.siimkinks.sqlitemagic.utils.assertContainsUnwrapped
import com.siimkinks.sqlitemagic.utils.assertDoesNotContain
import com.siimkinks.sqlitemagic.utils.assertGeneratedSources
import com.siimkinks.sqlitemagic.utils.assertNotGeneratedSources
import com.siimkinks.sqlitemagic.utils.debugMigrationOptions
import com.siimkinks.sqlitemagic.utils.functionBody
import com.siimkinks.sqlitemagic.utils.hasMessage
import com.siimkinks.sqlitemagic.utils.insertBeforeLast
import com.siimkinks.sqlitemagic.utils.isOk
import com.siimkinks.sqlitemagic.utils.unwrapped
import com.siimkinks.sqlitemagic.utils.withGeneratedSource
import com.tschuchort.compiletesting.SourceFile
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

internal class GenClassesManagerContractTest {
  private val compiler = SqliteMagicCompiler(::genClassesManagerProcessingSteps)

  @TempDir
  lateinit var temporaryDirectory: Path

  @Test
  fun `generates the main database from optional and non-Long ID tables`() {
    compiler
      .compile(
        SourceFile.kotlin(
          name = "MainDatabaseTables.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Database
            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.Table

            @Database(name = "library.db", version = 7)
            class LibraryDatabase

            @Table("notes")
            data class Note(
              val text: String
            )

            @Table("books")
            data class Book(
              @Id(autoIncrement = false) val isbn: String,
              val title: String
            )
          """
        ),
        kspOptions = mapOf(
          OPTION_DB_VERSION to "7",
          OPTION_VARIANT_DEBUG to "true"
        )
      )
      .isOk()
      .assertGeneratedSources("SqliteMagicDatabase.kt")
      .withGeneratedSource("SqliteMagicDatabase.kt") { generatedSource ->
        generatedSource.assertContains(
          "public class SqliteMagicDatabase : GeneratedDatabase",
          """override val dbName: String? = "library.db"""",
          "override val dbVersion: Int = 7",
          "override val isDebug: Boolean = true",
          "SqliteMagic_Note_Adapter.TABLE_SCHEMA",
          "SqliteMagic_Book_Adapter.TABLE_SCHEMA",
          "override fun getNrOfTables(moduleName: String?): Int = 2"
        )
        generatedSource.assertDoesNotContain("createTemporarySchema")
      }
  }

  @Test
  fun `separates persistent and temporary schemas and preserves relationship order`() {
    compiler
      .compile(schemaTables())
      .isOk()
      .assertGeneratedSources("SqliteMagicDatabase.kt")
      .withGeneratedSource("SqliteMagicDatabase.kt") { generatedSource ->
        generatedSource.assertContains(
          "override fun applySchemaPragmas(connection: SQLiteConnection)",
          """connection.execSQL("PRAGMA foreign_keys = ON")""",
          "connection.execSQL(SqliteMagic_Parent_Adapter.TABLE_SCHEMA)",
          "connection.execSQL(SqliteMagic_Child_Adapter.TABLE_SCHEMA)",
          "connection.execSQL(SqliteMagic_SessionOwner_Adapter.TABLE_SCHEMA)",
          "connection.execSQL(SqliteMagic_SessionCache_Adapter.TABLE_SCHEMA)"
        )
        generatedSource.assertContainsUnwrapped(
          "override fun createSchema(connection: SQLiteConnection): Unit = " +
              "SqlUtil.createSchema(connection = connection, schema = this, temporary = false)",
          CREATE_TEMPORARY_SCHEMA_DELEGATION,
          "override fun migrateViews(connection: SQLiteConnection): Unit = " +
              "SqlUtil.migrateViews(connection = connection, schema = this)"
        )
        generatedSource
          .functionBody("createSchemaTables")
          .unwrapped()
          .assertContainsInOrder(
            "if (temporary)",
            "SqliteMagic_SessionOwner_Adapter.TABLE_SCHEMA",
            "SqliteMagic_SessionCache_Adapter.TABLE_SCHEMA",
            "else",
            "SqliteMagic_Parent_Adapter.TABLE_SCHEMA",
            "SqliteMagic_Child_Adapter.TABLE_SCHEMA"
          )
      }
      .apply {
        val database = environment.generatedDatabaseElement()
        val tablesByName = database.tables.associateBy(TableElement::tableName)

        assertThat(DatabaseStructure.from(CreationOrderedTables.from(database.tables)))
          .isEqualTo(
            DatabaseStructure(
              tables = mapOf(
                "parents" to TableStructure.from(tablesByName.getValue("parents")),
                "children" to TableStructure.from(tablesByName.getValue("children"))
              ),
              temporaryTables = mapOf(
                "session_owners" to TableStructure.from(tablesByName.getValue("session_owners")),
                "session_cache" to TableStructure.from(tablesByName.getValue("session_cache"))
              )
            )
          )
      }
  }

  @Test
  fun `generates clear counts and the empty-module gate`() {
    compiler
      .compile(
        SourceFile.kotlin(
          name = "Empty.kt",
          contents = """
            package $PACKAGE

            class Empty
          """
        )
      )
      .isOk()
      .assertNotGeneratedSources("SqliteMagicDatabase.kt")

    compiler
      .compile(
        SourceFile.kotlin(
          name = "TransformerTable.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Table
            import com.siimkinks.sqlitemagic.annotation.transformer.DbValueToObject
            import com.siimkinks.sqlitemagic.annotation.transformer.ObjectToDbValue

            data class Token(val value: String)

            data class NumericToken(val value: Long)

            object TokenTransformers {
              @ObjectToDbValue
              fun toDatabaseValue(value: Token): String = value.value

              @DbValueToObject
              fun fromDatabaseValue(value: String): Token = Token(value)
            }

            object NumericTokenTransformers {
              @ObjectToDbValue
              fun toDatabaseValue(value: NumericToken): Long = value.value

              @DbValueToObject
              fun fromDatabaseValue(value: Long): NumericToken = NumericToken(value)
            }

            @Table("transformed_values")
            data class TransformedValue(
              val token: Token,
              val numericToken: NumericToken
            )
          """
        )
      )
      .isOk()
      .assertGeneratedSources("SqliteMagicDatabase.kt")
      .withGeneratedSource("SqliteMagicDatabase.kt") { generatedSource ->
        generatedSource.assertContains(
          "override val dbName: String? = null",
          "override val submoduleNames: Array<String>?",
          "get() = null",
          """connection.execSQL("DELETE FROM main.\"transformed_values\"")""",
          """changedTables.add("transformed_values")"""
        )
        generatedSource.assertContainsUnwrapped(
          "override fun clearData(connection: SQLiteConnection): MutableScatterSet<String> = " +
              "SqlUtil.clearData(connection = connection, schema = this, tableCount = getNrOfTables(null))"
        )
      }
  }

  @Test
  fun `flags only non-null transformed columns with an implicit default in the schema snapshot`() {
    compiler
      .compile(
        SourceFile.kotlin(
          name = "Books.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Column
            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.Table
            import com.siimkinks.sqlitemagic.annotation.transformer.DbValueToObject
            import com.siimkinks.sqlitemagic.annotation.transformer.ObjectToDbValue

            enum class Status { DRAFT, PUBLISHED }

            object StatusTransformers {
              @ObjectToDbValue
              fun toDatabaseValue(value: Status): String = value.name

              @DbValueToObject
              fun fromDatabaseValue(value: String): Status = Status.valueOf(value)
            }

            @Table("books")
            data class Book(
              @Id val id: Long? = null,
              val title: String,
              val status: Status,
              @Column(defaultValue = "'DRAFT'")
              val reviewStatus: Status,
              val archivedStatus: Status?
            )
          """
        )
      )
      .isOk()
      .apply {
        val table = environment
          .generatedDatabaseElement()
          .tables
          .single()

        assertThat(
          TableStructure
            .from(table)
            .columns
            .filter(ColumnStructure::transformedImplicitDefault)
            .map(ColumnStructure::name)
        ).containsExactly("status")
      }
  }

  @Test
  fun `generates public submodule aggregation and module-aware adapters`() {
    val submodule = compiler
      .compile(
        SourceFile.kotlin(
          name = "FeatureDatabase.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.SubmoduleDatabase
            import com.siimkinks.sqlitemagic.annotation.Table

            @SubmoduleDatabase("feature")
            class FeatureDatabase

            @Table("feature_items")
            data class FeatureItem(
              @Id val id: Long,
              val name: String
            )
          """
        )
      )
      .isOk()
      .assertGeneratedSources(
        "FeatureGeneratedClassesManager.kt",
        "SqliteMagic_FeatureItem_Adapter.kt"
      )
      .withGeneratedSource("FeatureGeneratedClassesManager.kt") {
        it.assertContains(
          "public object FeatureGeneratedClassesManager",
          "public fun getNrOfTables(moduleName: String?): Int = 1"
        )
      }
      .withGeneratedSource("SqliteMagic_FeatureItem_Adapter.kt") {
        it.assertContains("""override val moduleName: String? = "Feature"""")
      }

    compiler
      .compile(
        mainDatabaseWithSubmodule(),
        classpaths = listOf(submodule.outputDirectory)
      )
      .isOk()
      .assertGeneratedSources("SqliteMagicDatabase.kt")
      .withGeneratedSource("SqliteMagicDatabase.kt") {
        it.assertContainsUnwrapped(
          "FeatureGeneratedClassesManager.applySchemaPragmas(connection)",
          "FeatureGeneratedClassesManager.createSchemaTables(connection = connection, temporary = temporary)",
          "FeatureGeneratedClassesManager.collectGeneratedViews(views = views)",
          "FeatureGeneratedClassesManager.createSchemaIndexes(connection = connection, temporary = temporary)",
          "FeatureGeneratedClassesManager.clearTables(connection = connection, changedTables = changedTables)",
          "FeatureGeneratedClassesManager.collectForeignKeys(foreignKeys = foreignKeys)",
          CREATE_TEMPORARY_SCHEMA_DELEGATION,
          "override val submoduleNames: Array<String>?",
          """get() = arrayOf("Feature")""",
          """"Feature" -> FeatureGeneratedClassesManager.getNrOfTables(moduleName)"""
        )
      }
  }

  @Test
  fun `collects the foreign keys that deletes cascade through`() {
    compiler
      .compile(
        SourceFile.kotlin(
          name = "CascadingTables.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Column
            import com.siimkinks.sqlitemagic.annotation.ForeignKey
            import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.CASCADE
            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.Table

            @Table("authors")
            data class Author(@Id val id: Long?)

            @Table("books")
            data class Book(
              @Id val id: Long?,
              @Column(handleRecursively = false) @ForeignKey(onDelete = CASCADE) val author: Author
            )

            @Table("chapters")
            data class Chapter(
              @Id val id: Long?,
              @ForeignKey(onDelete = CASCADE) val book: Book
            )

            @Table("reviews")
            data class Review(
              @Id val id: Long?,
              val book: Book
            )

            @Table("folders")
            data class Folder(
              @Id val id: Long?,
              @Column(handleRecursively = false) @ForeignKey(onDelete = CASCADE) val parent: Folder?
            )
          """
        )
      )
      .isOk()
      .withGeneratedSource("SqliteMagicDatabase.kt") { generatedSource ->
        assertThat(
          generatedSource
            .functionBody("collectForeignKeys")
            .unwrapped()
        ).isEqualTo(
          "foreignKeys: MutableList<GeneratedForeignKey>) { " +
              """foreignKeys.add(GeneratedForeignKey(table = "books", columns = arrayOf("author"), """ +
              """referencedTable = "authors", referencedColumns = arrayOf("id"), """ +
              """onDelete = ForeignKeyAction.CASCADE)) """ +
              """foreignKeys.add(GeneratedForeignKey(table = "chapters", columns = arrayOf("book"), """ +
              """referencedTable = "books", referencedColumns = arrayOf("id"), """ +
              """onDelete = ForeignKeyAction.CASCADE)) """ +
              """foreignKeys.add(GeneratedForeignKey(table = "folders", columns = arrayOf("parent"), """ +
              """referencedTable = "folders", referencedColumns = arrayOf("id"), """ +
              """onDelete = ForeignKeyAction.CASCADE)) } """
        )
      }
  }

  @ParameterizedTest(name = "persistent tables declared first: {0}")
  @ValueSource(booleans = [true, false])
  fun `collects foreign keys of persistent and temporary tables that share names`(persistentTablesFirst: Boolean) {
    val persistentTables = """
      @Table("author")
      data class Author(@Id val id: Long?)

      @Table("book")
      data class Book(
        @Id val id: Long?,
        @Index @ForeignKey(onDelete = CASCADE) val author: Author
      )
    """
    val temporaryTables = """
      @Table("author", options = [TEMPORARY])
      data class DraftAuthor(@Id val id: Long?)

      @Table("book", options = [TEMPORARY])
      data class DraftBook(
        @Id val id: Long?,
        @Index @ForeignKey(onDelete = CASCADE) val author: DraftAuthor
      )

      @Table("chapter", options = [TEMPORARY])
      data class DraftChapter(
        @Id val id: Long?,
        @Index @ForeignKey(onDelete = CASCADE) val book: DraftBook
      )
    """
    compiler
      .compile(
        SourceFile.kotlin(
          name = "SharedNames.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.ForeignKey
            import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.CASCADE
            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.Index
            import com.siimkinks.sqlitemagic.annotation.Table
            import com.siimkinks.sqlitemagic.annotation.TableOption.TEMPORARY
          """ + when {
            persistentTablesFirst -> persistentTables + temporaryTables
            else -> temporaryTables + persistentTables
          }
        )
      )
      .isOk()
      .withGeneratedSource("SqliteMagicDatabase.kt") { generatedSource ->
        assertThat(
          generatedSource
            .functionBody("collectForeignKeys")
            .unwrapped()
        ).isEqualTo(
          "foreignKeys: MutableList<GeneratedForeignKey>) { " +
              """foreignKeys.add(GeneratedForeignKey(table = "book", columns = arrayOf("author"), """ +
              """referencedTable = "author", referencedColumns = arrayOf("id"), """ +
              """onDelete = ForeignKeyAction.CASCADE)) """ +
              """foreignKeys.add(GeneratedForeignKey(table = "chapter", columns = arrayOf("book"), """ +
              """referencedTable = "book", referencedColumns = arrayOf("id"), """ +
              """onDelete = ForeignKeyAction.CASCADE)) } """
        )
      }
  }

  @Test
  fun `entity statements reach only their own table when a temporary table shares its name`() {
    val compilation = compiler
      .compile(
        SourceFile.kotlin(
          name = "SharedName.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.Table
            import com.siimkinks.sqlitemagic.annotation.TableOption.TEMPORARY

            @Table("author")
            data class Author(@Id(autoIncrement = false) val id: Long, val name: String)

            @Table("author", options = [TEMPORARY])
            data class DraftAuthor(@Id(autoIncrement = false) val id: Long, val name: String)
          """
        )
      )
      .isOk()
    val database = compilation.database()

    mapOf(
      "Author" to "main",
      "DraftAuthor" to "temp"
    ).forEach { (model, schema) ->
      @Suppress("UNCHECKED_CAST")
      val adapter = compilation
        .loadClass("com.siimkinks.sqlitemagic.SqliteMagic_${model}_Adapter")
        .getField("INSTANCE")
        .get(null) as EntityIdentityAdapter<Any>
      val entity = compilation
        .loadClass("$PACKAGE.$model")
        .getConstructor(Long::class.java, String::class.java)

      val names = BundledSQLiteDriver()
        .open(":memory:")
        .use { connection ->
          database.createSchema(connection)
          database.createTemporarySchema(connection)
          fun names() = listOf("main", "temp").associateWith { schema ->
            connection
              .prepare("""SELECT name FROM $schema."author" ORDER BY id""")
              .use { statement ->
                buildList {
                  while (statement.step()) {
                    add(statement.getText(0))
                  }
                }
              }
          }
          connection.execSQL("""INSERT INTO main."author" VALUES (1, 'seed')""")
          connection.execSQL("""INSERT INTO temp."author" VALUES (1, 'seed')""")
          buildList {
            connection
              .prepare(adapter.insertSql.format(""))
              .use { statement ->
                adapter.bindToInsertStatement(
                  statement = statement,
                  entity = entity.newInstance(2L, "inserted"),
                  generatedRelationshipIds = emptyMap()
                )
                statement.step()
              }
            add(names())
            connection
              .prepare(
                adapter
                  .updateStatementSql("id")
                  .format("")
              )
              .use { statement ->
                adapter.bindToUpdateStatement(
                  statement = statement,
                  entity = entity.newInstance(1L, "updated"),
                  columnName = "id",
                  generatedRelationshipIds = emptyMap()
                )
                statement.step()
              }
            add(names())
            connection.execSQL("DELETE FROM ${adapter.tableSource}")
            add(names())
          }
        }

      val otherSchema = listOf("main", "temp").single { it != schema }
      assertWithMessage(model)
        .that(names)
        .containsExactly(
          mapOf(schema to listOf("seed", "inserted"), otherSchema to listOf("seed")),
          mapOf(schema to listOf("updated", "inserted"), otherSchema to listOf("seed")),
          mapOf(schema to emptyList(), otherSchema to listOf("seed"))
        )
        .inOrder()
    }
  }

  @Test
  fun `clears the tables that deletes cascade into before the tables they reference`() {
    compiler
      .compile(
        SourceFile.kotlin(
          name = "ClearedTables.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Column
            import com.siimkinks.sqlitemagic.annotation.ForeignKey
            import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.CASCADE
            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.Table

            @Table("authors")
            data class Author(@Id val id: Long?)

            @Table("folders")
            data class Folder(
              @Id val id: Long?,
              @Column(handleRecursively = false) @ForeignKey(onDelete = CASCADE) val pinned: Shortcut?
            )

            @Table("shortcuts")
            data class Shortcut(
              @Id val id: Long?,
              @Column(handleRecursively = false) @ForeignKey(onDelete = CASCADE) val folder: Folder?
            )

            @Table("books")
            data class Book(
              @Id val id: Long?,
              @ForeignKey(onDelete = CASCADE) val author: Author
            )

            @Table("chapters")
            data class Chapter(
              @Id val id: Long?,
              @ForeignKey(onDelete = CASCADE) val book: Book,
              @ForeignKey(onDelete = CASCADE) val author: Author
            )

            @Table("reviews")
            data class Review(
              @Id val id: Long?,
              val book: Book
            )
          """
        )
      )
      .isOk()
      .withGeneratedSource("SqliteMagicDatabase.kt") { generatedSource ->
        assertThat(
          Regex("""changedTables\.add\("(\w+)"\)""")
            .findAll(generatedSource.functionBody("clearTables"))
            .map { it.groupValues[1] }
            .toList()
        )
          .containsExactly("folders", "shortcuts", "chapters", "books", "authors", "reviews")
          .inOrder()
      }
  }

  @Test
  fun `warns about foreign keys that no index covers`() {
    val result = compiler.compile(
      SourceFile.kotlin(
        name = "ForeignKeyIndexes.kt",
        contents = """
          package $PACKAGE

          import com.siimkinks.sqlitemagic.annotation.Column
          import com.siimkinks.sqlitemagic.annotation.Embedded
          import com.siimkinks.sqlitemagic.annotation.ForeignKey
          import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.CASCADE
          import com.siimkinks.sqlitemagic.annotation.Id
          import com.siimkinks.sqlitemagic.annotation.Index
          import com.siimkinks.sqlitemagic.annotation.Table
          import com.siimkinks.sqlitemagic.annotation.Unique

          @Table("authors")
          data class Author(@Id val id: Long?)

          data class Credits(@ForeignKey(onDelete = CASCADE) val editor: Author)

          @Index("leading_index")
          @Table("leading_books")
          data class LeadingBook(
            @Id val id: Long?,
            @Column(belongsToIndex = "leading_index") @ForeignKey(onDelete = CASCADE) val author: Author,
            @Column(belongsToIndex = "leading_index") val title: String
          )

          @Index("trailing_index")
          @Table("trailing_books")
          data class TrailingBook(
            @Id val id: Long?,
            @Column(belongsToIndex = "trailing_index") val title: String,
            @Column(belongsToIndex = "trailing_index") @ForeignKey(onDelete = CASCADE) val author: Author
          )

          @Table("books")
          data class Book(
            @Id val id: Long?,
            @Index @ForeignKey(onDelete = CASCADE) val indexed: Author,
            @Unique @ForeignKey(onDelete = CASCADE) val unique: Author,
            val withoutForeignKey: Author,
            @ForeignKey(onDelete = CASCADE) val unindexed: Author,
            @Embedded val credits: Credits
          )
        """
      )
    )
      .isOk()

    assertThat(
      Regex("""@ForeignKey of (\S+) has no index""")
        .findAll(result.messages)
        .map { it.groupValues[1] }
        .toList()
    ).containsExactly("TrailingBook.author", "Book.unindexed", "Book.credits.editor")
    result.hasMessage(
      """so every row deleted from "authors" reads the whole "books" table. Add @Index to Book.unindexed"""
    )
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("modulesWithoutManagerContents")
  fun `rejects SqliteMagic annotations in a module without manager contents`(
    fileName: String,
    contents: String
  ) {
    compiler
      .compile(
        SourceFile.kotlin(
          name = fileName,
          contents = contents
        )
      )
      .assertCompilationError(
        "SqliteMagic annotations require at least one @Table or @View in the same module",
        fileName
      )
      .assertNotGeneratedSources("FeatureGeneratedClassesManager.kt", "SqliteMagicDatabase.kt")
  }

  @Test
  fun `persists complete debug migration state`() {
    compiler
      .compile(
        schemaTables(),
        kspOptions = debugMigrationOptions(projectDirectory = temporaryDirectory)
      )
      .isOk()
      .assertGeneratedSources("SqliteMagicDatabase.kt")

    temporaryDirectory
      .resolve("db/latest-debug.struct")
      .readText()
      .assertContains(
        """"parents"""",
        """"children"""",
        """"indices":{}""",
        """"temporaryTables"""",
        "session_owners",
        "session_cache"
      )
  }

  @Test
  fun `reads the migration scripts of a shared database from its generated sources`() {
    DatabaseStructureJson.write(
      file = temporaryDirectory.resolve("db/latest-shared.struct").toFile(),
      structure = DatabaseStructure()
    )

    compiler
      .compile(
        schemaTables(),
        SourceFile.kotlin(
          name = "SqliteMagicDatabaseScripts.kt",
          contents = """
            package com.siimkinks.sqlitemagic

            internal object SqliteMagicDatabaseScripts {
              fun migrationScript(name: String, isDebug: Boolean): List<String>? = null
            }
          """
        ),
        kspOptions = debugMigrationOptions(
          projectDirectory = temporaryDirectory,
          isShared = true
        )
      )
      .isOk()
      .withGeneratedSource("SqliteMagicDatabase.kt") {
        it.assertContainsUnwrapped(
          "override val dbVersion: Int = 1",
          "override val debugDbVersion: Int = 1_001",
          "override val isDebug: Boolean = false",
          "override fun migrationScript(name: String, isDebug: Boolean): List<String>? = " +
              "SqliteMagicDatabaseScripts.migrationScript(name, isDebug)"
        )
      }
  }

  @Test
  fun `creates tables whose table, column and referenced table names are SQL keywords`() {
    compiler
      .compile(
        SourceFile.kotlin(
          name = "KeywordTables.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Column
            import com.siimkinks.sqlitemagic.annotation.ForeignKey
            import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.CASCADE
            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.Table

            @Table("order")
            data class Order(
              @Id val id: Long?,
              val group: String?,
              val index: Int
            )

            @Table("select")
            data class Select(
              @Id val id: Long?,
              @Column(handleRecursively = true) @ForeignKey(onDelete = CASCADE) val order: Order
            )
          """
        ),
        kspOptions = debugMigrationOptions(projectDirectory = temporaryDirectory)
      )
      .isOk()
    val structure = checkNotNull(
      DatabaseStructureJson.read(temporaryDirectory.resolve("db/latest-debug.struct").toFile())
    )

    val remainingRows = BundledSQLiteDriver()
      .open(":memory:")
      .use { connection ->
        connection.execSQL("PRAGMA foreign_keys = ON")
        structure.tables.values.forEach { connection.execSQL(it.schema) }
        connection.execSQL("""INSERT INTO "order" ("group", "index") VALUES ('a', 1)""")
        connection.execSQL("""INSERT INTO "select" ("order") VALUES (1)""")
        connection.execSQL("""DELETE FROM "order"""")
        connection
          .prepare("""SELECT COUNT(*) FROM "select"""")
          .use { statement ->
            statement.step()
            statement.getLong(0)
          }
      }

    assertThat(remainingRows).isEqualTo(0L)
  }

  @Test
  fun `restores debug migration state when manager generation fails`() {
    val structureFile = temporaryDirectory
      .resolve("db/latest-debug.struct")
      .toFile()
    DatabaseStructureJson.write(
      file = structureFile,
      structure = DatabaseStructure()
    )
    val versionFile = temporaryDirectory.resolve("db/latest_debug.version")
    versionFile.writeText("1007")

    SqliteMagicCompilation
      .compile(
        schemaTables(),
        kspOptions = debugMigrationOptions(projectDirectory = temporaryDirectory),
        processingStepsFactory = { environment ->
          genClassesManagerProcessingSteps(environment)
            .insertBeforeLast(ReserveManagerFileStep(environment))
        }
      )
      .assertCompilationError("SqliteMagicDatabase")

    assertThat(DatabaseStructureJson.read(structureFile))
      .isEqualTo(DatabaseStructure())
    assertThat(versionFile.readText())
      .isEqualTo("1007")
    assertThat(temporaryDirectory.resolve("src/debug/assets/1008.sql").exists())
      .isFalse()
  }

  @Test
  fun `includes tables and indexes generated in later rounds before finalizing the manager`() {
    SqliteMagicCompilation
      .compile(
        SourceFile.kotlin(
          name = "Initial.kt",
          contents = """
            package $PACKAGE

            class Initial
          """
        ),
        processingStepsFactory = { environment ->
          genClassesManagerProcessingSteps(environment)
            .insertBeforeLast(
              GeneratedSourceStep(
                environment = environment,
                fileName = "LateTable",
                contents = """
                  package $PACKAGE

                  import com.siimkinks.sqlitemagic.annotation.Index
                  import com.siimkinks.sqlitemagic.annotation.Table

                  @Table("late_tables")
                  data class LateTable(@Index("late_index") val value: String)
                """
              )
            )
        }
      )
      .isOk()
      .assertGeneratedSources(
        "SqliteMagic_LateTable_Adapter.kt",
        "SqliteMagicDatabase.kt"
      )
      .withGeneratedSource("SqliteMagicDatabase.kt") {
        it.assertContains(
          "connection.execSQL(SqliteMagic_LateTable_Adapter.TABLE_SCHEMA)",
          "override fun getNrOfTables(moduleName: String?): Int = 1",
          "late_index"
        )
      }
      .apply {
        assertThat(environment.indexElements.values.map(IndexElement::name))
          .containsExactly("late_index")
      }
  }

  companion object {
    private const val CREATE_TEMPORARY_SCHEMA_DELEGATION =
      "override fun createTemporarySchema(connection: SQLiteConnection): Unit = " +
          "SqlUtil.createSchema(connection = connection, schema = this, temporary = true)"

    @JvmStatic
    fun modulesWithoutManagerContents() = listOf(
      Arguments.of(
        "EmptyFeatureDatabase.kt",
        """
          package $PACKAGE

          import com.siimkinks.sqlitemagic.annotation.SubmoduleDatabase

          @SubmoduleDatabase("feature")
          class FeatureDatabase
        """
      ),
      Arguments.of(
        "TransformersOnly.kt",
        """
          package $PACKAGE

          import com.siimkinks.sqlitemagic.annotation.transformer.DbValueToObject
          import com.siimkinks.sqlitemagic.annotation.transformer.ObjectToDbValue

          data class Token(val value: String)

          object TokenTransformers {
            @ObjectToDbValue
            fun toDatabaseValue(value: Token): String = value.value

            @DbValueToObject
            fun fromDatabaseValue(value: String): Token = Token(value)
          }
        """
      )
    )
  }
}

private class ReserveManagerFileStep(
  private val environment: Environment
) : ProcessingStep {
  override fun finish(): ProcessingStepResult {
    val className = environment.getGenClassesManagerClassName()
    environment.codeGenerator
      .createNewFile(
        dependencies = Dependencies(aggregating = true),
        packageName = className.packageName,
        fileName = className.simpleName
      )
      .bufferedWriter()
      .use { it.write("package ${className.packageName}\nclass ${className.simpleName}\n") }
    return Continue
  }
}
