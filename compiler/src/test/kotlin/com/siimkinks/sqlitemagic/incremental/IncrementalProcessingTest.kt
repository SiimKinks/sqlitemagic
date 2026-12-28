package com.siimkinks.sqlitemagic.incremental

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.siimkinks.sqlitemagic.utils.debugMigrationOptions
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files

private const val ROOT = "com.siimkinks.sqlitemagic"
private val DATABASE_VERSION = Regex("""dbVersion: Int = ([\d_]+)""")

private class Edit(
  val name: String,
  val detachedUnits: Set<String> = emptySet(),
  val apply: IncrementalModule.() -> Unit
)

internal class IncrementalProcessingTest {
  @TempDir
  lateinit var directory: File

  @TestFactory
  fun `matches a full run after each edit`(): List<DynamicTest> = listOf(
    scenario(
      name = "models",
      Edit("edits a model") {
        author(property = "val email: String?")
      },
      Edit("adds a model") {
        write("Aardvark.kt", table(name = "Aardvark"))
      },
      Edit("renames a model") {
        delete("Aardvark.kt")
        write("Zebra.kt", table(name = "Zebra"))
      },
      Edit("moves a model to another file") {
        delete("Zebra.kt")
        write("Animals.kt", table(name = "Zebra") + "\nclass Unrelated")
      },
      Edit("removes a model") { delete("Animals.kt") },
      Edit("edits an unrelated file") {
        write("Unrelated.kt", "package test\n\nclass Unrelated { val value = 1 }")
      }
    ),
    scenario(
      name = "relationships",
      Edit("adds a relationship") {
        write("Tag.kt", table(name = "Tag", property = "val author: Author"))
      },
      Edit("changes the type of a relationship target's id") {
        author(id = "String")
      },
      Edit("renames a relationship target's table") {
        write(
          "Author.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.annotation.*

            @Table("writer")
            data class Author(@Id @Column val id: Long, @Column val name: String)
          """
        )
      },
      Edit("removes a relationship") { write("Tag.kt", table(name = "Tag")) },
      Edit("adds a chain of relationships") {
        write("Publisher.kt", table(name = "Publisher"))
        author(property = "val publisher: Publisher")
        write("Tag.kt", table(name = "Tag", property = "val author: Author"))
      },
      Edit("edits the table at the end of the chain") {
        write("Publisher.kt", table(name = "Publisher", property = "val city: String"))
      },
      Edit("renames the table at the end of the chain") {
        write(
          "Publisher.kt",
          table(name = "Publisher").replace(
            oldValue = "@Table",
            newValue = "@Table(\"press\")"
          )
        )
      }
    ),
    scenario(
      name = "foreign keys",
      Edit("references a table") {
        write("Tag.kt", table(name = "Tag", property = "@ForeignKey(Author::class) val author: Long"))
      },
      Edit("renames the referenced table") {
        write(
          "Author.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.annotation.*

            @Table("writer")
            data class Author(@Id @Column val id: Long, @Column val name: String)
          """
        )
      },
      Edit("references several columns") {
        write(
          "Tag.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.annotation.*

            @Table
            @ForeignKey(Author::class, columns = ["id", "name"], referencedColumns = ["id", "name"])
            data class Tag(@Id val id: Long, val name: String)
          """
        )
      },
      Edit("renames the class of a referenced table") {
        delete("Author.kt")
        write("Writer.kt", table(name = "Writer", property = "val name: String"))
        write("Tag.kt", table(name = "Tag", property = "@ForeignKey(Writer::class) val writer: Long"))
      },
      Edit("removes the foreign key") { write("Tag.kt", table(name = "Tag")) }
    ),
    scenario(
      name = "transformers",
      Edit("adds a transformed column") {
        author(property = "val email: Email")
      },
      Edit(
        name = "changes a transformer without touching its table",
        detachedUnits = setOf("table test.Author", "table test.Book")
      ) { emailTransformer(serialized = "String?") },
      Edit("edits an unrelated file after a table was rewritten") {
        write("Unrelated.kt", "package test\n\nclass Unrelated")
      },
      Edit("edits an unrelated file again") {
        write("Unrelated.kt", "package test\n\nclass Unrelated { val value = 1 }")
      },
      Edit("adds a transformer") {
        write(
          "Phone.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.annotation.transformer.*

            class Phone(val value: String)

            @ObjectToDbValue
            fun phoneToDb(phone: Phone): String = phone.value

            @DbValueToObject
            fun phoneFromDb(value: String): Phone = Phone(value)
          """
        )
      },
      Edit("removes a transformer") { delete("Phone.kt") }
    ),
    scenario(
      name = "shared shapes",
      Edit("uses an embedded and an inherited shape") {
        write(
          "Address.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.annotation.*

            data class Address(@Column val street: String)
          """
        )
        write(
          "Named.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.annotation.*

            abstract class Named { @Column var label: String = "" }
          """
        )
        write(
          "Person.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.annotation.*

            @Table
            class Person : Named() {
              @Id @Column var id: Long = 0
              @Embedded var address: Address = Address("")
            }
          """
        )
      },
      Edit("edits the embedded shape") {
        write(
          "Address.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.annotation.*

            data class Address(@Column val street: String, @Column val city: String)
          """
        )
      },
      Edit("edits the inherited shape") {
        write(
          "Named.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.annotation.*

            abstract class Named { @Column var label: String = ""; @Column @Index var rank: Int = 0 }
          """
        )
      }
    ),
    scenario(
      name = "views",
      Edit("adds a view with an inferred query") {
        write(
          "AuthorNames.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.*
            import com.siimkinks.sqlitemagic.AuthorTable.Companion.AUTHOR
            import com.siimkinks.sqlitemagic.annotation.*

            @View
            data class AuthorNames(@ViewColumn("name") val name: String) {
              companion object {
                @ViewQuery
                val QUERY = authorNamesQuery()
              }
            }
          """
        )
        write(
          "AuthorQueries.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.*
            import com.siimkinks.sqlitemagic.AuthorTable.Companion.AUTHOR

            fun authorNamesQuery() = SELECT.COLUMN(AUTHOR.NAME) FROM AUTHOR
          """
        )
      },
      Edit("edits a table the view does not read") { write("Tag.kt", table(name = "Tag")) },
      Edit("edits a table the view reads") { author(property = "val age: Int") },
      Edit("edits a file that only uses generated code") {
        write(
          "Repository.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.*
            import com.siimkinks.sqlitemagic.BookTable.Companion.BOOK

            fun books() = SELECT FROM BOOK
          """
        )
      },
      Edit("removes the view") { delete("AuthorNames.kt") }
    ),
    scenario(
      name = "database configuration",
      Edit("adds a database") {
        write(
          "Db.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.annotation.Database

            @Database(name = "a.db", version = 2)
            interface Db
          """
        )
      },
      Edit("edits the database") {
        write(
          "Db.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.annotation.Database

            @Database(name = "b.db", version = 3)
            interface Db
          """
        )
      },
      Edit(
        name = "turns the module into a submodule",
        detachedUnits = setOf("table test.Author", "table test.Book")
      ) {
        write(
          "Db.kt",
          """
            package test

            import com.siimkinks.sqlitemagic.annotation.SubmoduleDatabase

            @SubmoduleDatabase("library")
            interface Db
          """
        )
      },
      Edit("edits the submodule") { write("Tag.kt", table(name = "Tag")) }
    ),
    scenario(
      name = "models that use generated code",
      Edit("adds the models") {
        write("Lazy.kt", table(name = "Lazy") + " { val author by lazy { $ROOT.AuthorTable.AUTHOR } }")
        write("Chained.kt", table(name = "Chained") + " { val lazy by lazy { $ROOT.LazyTable.LAZY } }")
        write(
          "Sorted.kt",
          table(name = "Sorted") + """ : Comparable<$ROOT.AuthorTable> {
            override fun compareTo(other: $ROOT.AuthorTable) = 0
          }"""
        )
        write("Queries.kt", "package test\n\nfun books() = $ROOT.BookTable.BOOK")
      },
      Edit("edits a model that they do not use") { write("Tag.kt", table(name = "Tag")) },
      Edit("edits a model to reach generated code through an unchanged file") {
        write("Tag.kt", table(name = "Tag") + " { val books by lazy { books() } }")
      }
    ),
    scenario(
      name = "transformer files with a property of the same name",
      Edit("adds the transformers") {
        listOf("Phone", "Address").forEach { name ->
          write(
            "$name.kt",
            """
              package test

              import com.siimkinks.sqlitemagic.annotation.transformer.*

              private const val PREFIX = "$name"

              @ObjectToDbValue
              fun to$name(value: $name): String = PREFIX + value.text

              @DbValueToObject
              fun from$name(value: String): $name = $name(value)
            """
          )
          write("${name}Value.kt", "package test\n\nclass $name(val text: String)")
        }
        write("Contact.kt", table(name = "Contact", property = "val phone: Phone, @Column val address: Address"))
      },
      Edit("edits a model") { write("Tag.kt", table(name = "Tag")) }
    )
  )

  @Test
  fun `reuses the previous output when no processed source changed`() {
    val module = module()
    val initial = module.runIncrementally()

    val unrelated = module
      .write("Unrelated.kt", "package test\n\nclass Unrelated")
      .runIncrementally()
    val consumer = module
      .write("Consumer.kt", "package test\n\nval table = $ROOT.AuthorTable.AUTHOR")
      .runIncrementally()

    assertThat(unrelated).isEqualTo(initial.copy(collectedTables = emptySet()))
    assertThat(consumer).isEqualTo(initial.copy(collectedTables = emptySet()))
  }

  @Test
  fun `keeps the debug database version until the schema or its history changes`() {
    val project = directory.resolve("project")

    val actual = debugVersions(
      project,
      {},
      { write("Unrelated.kt", "package test\n\nclass Unrelated") },
      { author(property = "val email: String?") },
      { write("Unrelated.kt", "package test\n\nclass Unrelated { val value = 1 }") },
      {
        project.resolve("db/latest_debug.version").writeText("1007")
        write("Unrelated.kt", "package test\n\nclass Unrelated { val value = 2 }")
      }
    )

    assertThat(actual)
      .containsExactly(
        "1_000" to setOf("author"),
        "1_000" to emptySet<String>(),
        "1_001" to setOf("author"),
        "1_001" to emptySet<String>(),
        "1_007" to setOf("author")
      )
      .inOrder()
  }

  @Test
  fun `retries a failed debug migration`() {
    val project = directory.resolve("project")
    val assets = project.resolve("src/debug/assets")

    val actual = debugVersions(
      project,
      {},
      {
        assets.deleteRecursively()
        assets.parentFile.mkdirs()
        assets.writeText("not a directory")
        author(property = "val email: String?")
      },
      {
        check(assets.delete())
        write("Unrelated.kt", "package test\n\nclass Unrelated")
      },
      { write("Unrelated.kt", "package test\n\nclass Unrelated { val value = 1 }") }
    )

    assertThat(actual)
      .containsExactly(
        "1_000" to setOf("author"),
        "1" to setOf("author"),
        "1_001" to setOf("author"),
        "1_001" to emptySet<String>()
      )
      .inOrder()
  }

  @Test
  fun `drops the generated code of the last model`() {
    val module = IncrementalModule(directory).author()
    module.runIncrementally()

    val actual = module
      .delete("Author.kt")
      .write("Unrelated.kt", "package test\n\nclass Unrelated")
      .runIncrementally()

    assertThat(actual).isEqualTo(
      IncrementalRun(
        sources = emptyMap(),
        state = null,
        collectedTables = emptySet()
      )
    )
  }

  @Test
  fun `keeps models that another processor generates`() {
    val module = module(
      GeneratedSourceProvider { name ->
        """
          @com.siimkinks.sqlitemagic.annotation.Table
          data class $name(@com.siimkinks.sqlitemagic.annotation.Id val id: Long, val title: String)
        """
      }
    )
    module.runIncrementally()

    listOf<IncrementalModule.() -> Unit>(
      {
        write(
          "Tag.kt",
          """
            package test

            @Deprecated("")
            class Tag
          """
        )
      },
      { write("Unrelated.kt", "package test\n\nclass Unrelated") },
      { author(property = "val email: String?") },
      { delete("Tag.kt") },
      { write("Unrelated.kt", "package test\n\nclass Unrelated { val value = 1 }") }
    ).forEach { edit ->
      module.edit()
      module.assertMatchesFullRun(description = "generated model")
    }
  }

  @Test
  fun `fails when a changed model uses an existing type of another processor`() {
    val module = module(GeneratedSourceProvider { name -> "interface $name" })
      .write("Kind.kt", """package test; @Deprecated("") class Kind""")
      .write("Item.kt", table(name = "Item"))
    module.runIncrementally()

    val failure = assertThrows<AssertionError> {
      module
        .write("Item.kt", table(name = "Item") + " : GeneratedKind")
        .runIncrementally()
    }

    assertThat(failure).hasMessageThat().contains(
      "Cannot resolve every type used by Item. Check for a misspelled or missing type or import first. " +
          "If another KSP processor generates the type, build again"
    )
    assertThat(module.runFully().collectedTables).containsExactly("author", "book", "item")
  }

  private fun scenario(name: String, vararg edits: Edit) = dynamicTest(name) {
    val module = IncrementalModule(Files.createTempDirectory(directory.toPath(), "scenario").toFile())
      .withInitialSources()
    module.assertMatchesFullRun(description = "$name: initial run")
    edits.forEach { edit ->
      edit.apply(module)
      val actual = module.assertMatchesFullRun(description = "$name: ${edit.name}")
      assertWithMessage("$name: ${edit.name}")
        .that(actual.detachedUnits)
        .isEqualTo(edit.detachedUnits)
    }
  }

  private fun module(vararg otherProcessors: SymbolProcessorProvider) = IncrementalModule(
    directory = directory,
    otherProcessors = otherProcessors.asList()
  ).withInitialSources()

  private fun IncrementalModule.withInitialSources() = this
    .author()
    .write("Book.kt", table(name = "Book", property = "val contact: Email?"))
    .emailTransformer()

  private fun IncrementalModule.assertMatchesFullRun(description: String): IncrementalRun {
    val actual = runIncrementally()
    val expected = runFully()
    assertWithMessage(description)
      .that(actual.sources)
      .isEqualTo(expected.sources)
    assertWithMessage(description)
      .that(actual.comparableState())
      .isEqualTo(expected.comparableState())
    return actual
  }

  private fun IncrementalModule.author(
    id: String = "Long",
    property: String = "val bio: String"
  ) = write(
    "Author.kt",
    """
      package test

      import com.siimkinks.sqlitemagic.annotation.*

      @Table
      data class Author(@Id @Column val id: $id, @Column val name: String, @Column $property)
    """
  )

  private fun IncrementalModule.emailTransformer(serialized: String = "String") = write(
    "Email.kt",
    """
      package test

      class Email(val value: String)
    """
  ).write(
    "EmailTransformer.kt",
    """
      package test

      import com.siimkinks.sqlitemagic.annotation.transformer.*

      object EmailTransformer {
        @ObjectToDbValue
        fun toDb(email: Email): $serialized = email.value

        @DbValueToObject
        fun fromDb(value: $serialized): Email = Email(value.orEmpty())
      }
    """
  )

  private fun debugVersions(
    project: File,
    vararg edits: IncrementalModule.() -> Unit
  ): List<Pair<String?, Set<String>>> {
    val module = IncrementalModule(
      directory = directory,
      options = debugMigrationOptions(projectDirectory = project.toPath())
    ).author()
    return edits.map { edit ->
      module.edit()
      val run = module.runIncrementally()
      val version = DATABASE_VERSION
        .find(run.sources.getValue("SqliteMagicDatabase.kt"))
        ?.groupValues
        ?.get(1)
      version to run.collectedTables
    }
  }

  private fun table(
    name: String,
    property: String = "val title: String"
  ) = """
    package test

    import com.siimkinks.sqlitemagic.annotation.*

    @Table
    data class $name(@Id @Column val id: Long, @Column $property)
  """.trimIndent()
}

private class GeneratedSourceProvider(
  private val declaration: (String) -> String
) : SymbolProcessorProvider {
  override fun create(environment: SymbolProcessorEnvironment) = object : SymbolProcessor {
    override fun process(resolver: Resolver): List<KSAnnotated> {
      resolver
        .getSymbolsWithAnnotation("kotlin.Deprecated")
        .filterIsInstance<KSClassDeclaration>()
        .forEach { declaration ->
          val name = "Generated${declaration.simpleName.asString()}"
          environment.codeGenerator
            .createNewFile(
              dependencies = Dependencies(
                aggregating = false,
                checkNotNull(declaration.containingFile)
              ),
              packageName = "test",
              fileName = name
            )
            .bufferedWriter()
            .use { it.write("package test\n\n" + declaration(name).trimIndent()) }
        }
      return emptyList()
    }
  }
}
