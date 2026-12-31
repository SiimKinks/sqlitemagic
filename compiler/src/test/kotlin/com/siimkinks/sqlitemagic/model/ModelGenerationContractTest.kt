package com.siimkinks.sqlitemagic.model

import com.siimkinks.sqlitemagic.utils.SqliteMagicCompiler
import com.siimkinks.sqlitemagic.utils.SqliteMagicSources.PACKAGE
import com.siimkinks.sqlitemagic.utils.assertContains
import com.siimkinks.sqlitemagic.utils.assertContainsUnwrapped
import com.siimkinks.sqlitemagic.utils.assertDoesNotContain
import com.siimkinks.sqlitemagic.utils.assertGeneratedSources
import com.siimkinks.sqlitemagic.utils.assertNoWarnings
import com.siimkinks.sqlitemagic.utils.isOk
import com.siimkinks.sqlitemagic.utils.withGeneratedSource
import com.tschuchort.compiletesting.SourceFile
import org.junit.jupiter.api.Test

internal class ModelGenerationContractTest {
  private val compiler = SqliteMagicCompiler(::modelProcessingSteps)

  @Test
  fun `generates String ID row readers and internal entry points by default`() {
    compiler
      .compile(libraryBookSource())
      .isOk()
      .withGeneratedSource("_LibraryBook.kt") {
        it.assertContains(
          "internal fun LibraryBook.insert()",
          "internal object LibraryBooks"
        )
      }
      .withGeneratedSource("SqliteMagic_LibraryBook_Dao.kt") {
        it.assertContains(
          "fun objectFromRow(statement: SQLiteStatement, startIndex: Int): LibraryBook",
          "id = statement.getText(startIndex)",
          "title = statement.getText(startIndex + 1)",
          "subtitle = statement.getTextOrNull(startIndex + 3)",
          "fun newInstanceWithOnlyId(id: String): LibraryBook",
          "bindText"
        )
      }
  }

  @Test
  fun `generates schema, column metadata, DAO binders and parsers, and visibility-aware CRUD entry points`() {
    compiler
      .compile(
        libraryBookSource(),
        SourceFile.kotlin(
          name = "InternalRecord.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.Table

            @Table
            internal data class InternalRecord(
              @Id val id: String
            )
          """
        ),
        kspOptions = mapOf(
          "sqlitemagic.kotlin.public.extensions" to "true"
        )
      )
      .isOk()
      .assertGeneratedSources(
        "SqliteMagic_LibraryBook_Dao.kt",
        "SqliteMagic_LibraryBook_Adapter.kt",
        "LibraryBookTable.kt",
        "_LibraryBook.kt"
      )
      .withGeneratedSource("SqliteMagic_LibraryBook_Adapter.kt") {
        it.assertContains(
          """CREATE TABLE IF NOT EXISTS \"library_books\" (""",
          """\"book_key\" TEXT NOT NULL PRIMARY KEY, """,
          """\"title_text\" TEXT NOT NULL DEFAULT 'untitled', """,
          """\"rating\" REAL NOT NULL DEFAULT 0.0, """,
          """\"subtitle\" TEXT DEFAULT NULL, """,
          """\"cover\" BLOB NOT NULL DEFAULT X'')""",
          "override val moduleName: String? = null",
          """override val tableName: String = "library_books"""",
          "override val insertSql: String =",
          """INSERT%s INTO main.\"library_books\"""",
          "internal object SqliteMagic_LibraryBook_Adapter",
          "EntityDefaultIdentityAdapter<LibraryBook>",
          "EntityIdentityStatementBinder<LibraryBook> by SqliteMagic_LibraryBook_Dao",
          "override fun identity(",
          "override fun hasIdentityValue(",
          "override fun updateStatementSql(",
          "override fun updatedColumns(columnName: String): Array<String> = arrayOf(",
          """"\"subtitle\"",""",
          "override val hasBlobs: Boolean = true"
        )
      }
      .withGeneratedSource("LibraryBookTable.kt") {
        it
          .assertContainsUnwrapped(
            "val LIBRARY_BOOK: LibraryBookTable",
            "val BOOK_KEY: UniqueColumn<LibraryBook, String, Required, String, String, Required, String>",
            "val TITLE_TEXT: Column<LibraryBook, String, Required, String, String, Required, String>",
            "val RATING: Column<LibraryBook, Double, Required, Double, Double, Required, Double>",
            "val SUBTITLE: Column<LibraryBook, String, SqlNullable, String?, String?, SqlNullable, String?>",
            "val COVER: Column<LibraryBook, ByteArray, Required, ByteArray, ByteArray, Required, ByteArray>"
          )
          .assertContains(
            "class LibraryBookTable",
            "Table<LibraryBook>",
            """uniqueColumn("book_key", SqlType.STRING)""",
            """column("title_text", SqlType.STRING)""",
            """column("rating", SqlType.DOUBLE)""",
            """nullableColumn("subtitle", SqlType.STRING)""",
            """column("cover", SqlType.BYTE_ARRAY)""",
            "override infix fun AS("
          )
      }
      .withGeneratedSource("SqliteMagic_LibraryBook_Dao.kt") {
        it.assertContains(
          "bindToInsertStatement",
          "bindToUpdateStatement",
          "bindNotNullForInsert",
          "bindNotNullForUpdate",
          "generatedRelationshipIds: Map<String, Long>",
          "values.clear()",
          "MutableScatterMap<String, Any>",
          "objectFromRow",
          "LibraryBook("
        )
      }
      .withGeneratedSource("_LibraryBook.kt") {
        it.assertContains(
          "public fun LibraryBook.insert()",
          "fun LibraryBook.update()",
          "fun LibraryBook.persist()",
          "fun LibraryBook.delete()",
          "object LibraryBooks",
          "fun deleteTable()",
          "fun insert(o: Iterable<LibraryBook>)",
          "fun update(o: Iterable<LibraryBook>)",
          "fun persist(o: Iterable<LibraryBook>)",
          "fun replaceAll(o: Collection<LibraryBook>)",
          "fun delete(o: Collection<LibraryBook>)",
          "= InsertBuilder(",
          "= UpdateBuilder(",
          "= PersistBuilder(",
          "= DeleteBuilder(",
          "= BulkInsertBuilder(",
          "= BulkUpdateBuilder(",
          "= BulkPersistBuilder(",
          "= ReplaceAllBuilder(",
          "table = LibraryBookTable.LIBRARY_BOOK",
          "= BulkDeleteBuilder(",
          "= DeleteTableBuilder(",
          "adapter = SqliteMagic_LibraryBook_Adapter",
          "entity = this"
        )
      }
      .withGeneratedSource("InternalRecordTable.kt") {
        it.assertContains("internal class InternalRecordTable")
      }
      .withGeneratedSource("SqliteMagic_InternalRecord_Adapter.kt") {
        it.assertContains("internal object SqliteMagic_InternalRecord_Adapter")
      }
      .withGeneratedSource("_InternalRecord.kt") {
        it.assertContains(
          "internal fun InternalRecord.insert()",
          "internal object InternalRecords"
        )
      }
  }

  @Test
  fun `keeps nullable relationship reads warning free`() {
    compiler
      .compile(
        SourceFile.kotlin(
          name = "NullableIdentityRelationship.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.Table

            @Table
            data class NullableIdentityTarget(
              @Id val id: Long? = null,
              val name: String = ""
            )

            @Table
            data class NullableIdentityOwner(
              @Id(autoIncrement = false) val id: Long,
              val target: NullableIdentityTarget,
              val optionalTarget: NullableIdentityTarget?
            )
          """
        )
      )
      .isOk()
      .assertGeneratedSources(
        "SqliteMagic_NullableIdentityTarget_Adapter.kt",
        "NullableIdentityTargetTable.kt",
        "SqliteMagic_NullableIdentityOwner_Dao.kt"
      )
      .withGeneratedSource("NullableIdentityTargetTable.kt") {
        it.assertContains("""nullableInputColumn("id", SqlType.LONG)""")
      }
      .withGeneratedSource("SqliteMagic_NullableIdentityTarget_Adapter.kt") {
        it.assertContains(
          """override val defaultIdentityColumnName: String = "id""""
        )
      }
      .withGeneratedSource("SqliteMagic_NullableIdentityOwner_Dao.kt") {
        it.assertContains(
          "newInstanceWithOnlyId(statement.getLong(startIndex + 1))",
          "optionalTarget = if (statement.isNull(startIndex + 2)) null else"
        )
      }
      .assertNoWarnings("SqliteMagic_NullableIdentityOwner_Dao.kt")
  }

  @Test
  fun `reads only plain nullable Long keys value first`() {
    compiler
      .compile(
        SourceFile.kotlin(
          name = "NullableKeys.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.Table
            import com.siimkinks.sqlitemagic.annotation.transformer.DbValueToObject
            import com.siimkinks.sqlitemagic.annotation.transformer.ObjectToDbValue

            data class KeyToken(val value: Long)

            @ObjectToDbValue
            fun keyTokenToDb(token: KeyToken): Long = token.value

            @DbValueToObject
            fun keyTokenFromDb(value: Long): KeyToken = KeyToken(value)

            @Table
            data class LongKey(
              @Id val id: Long? = null,
              val count: Long?
            )

            @Table
            data class IntKey(
              @Id(autoIncrement = false) val id: Int?
            )

            @Table
            data class TokenKey(
              @Id(autoIncrement = false) val id: KeyToken?
            )

            @Table
            class MutableLongKey {
              @Id var id: Long? = null
            }
          """
        )
      )
      .isOk()
      .withGeneratedSource("SqliteMagic_LongKey_Dao.kt") {
        it.assertContains(
          "id = statement.getLongOrNull(startIndex)",
          "count = if (statement.isNull(startIndex + 1)) null else statement.getLong(startIndex + 1)"
        )
      }
      .withGeneratedSource("SqliteMagic_IntKey_Dao.kt") {
        it.assertContains("id = if (statement.isNull(startIndex)) null else statement.getInt(startIndex)")
      }
      .withGeneratedSource("SqliteMagic_TokenKey_Dao.kt") {
        it.assertContains(
          "id = if (statement.isNull(startIndex)) null else keyTokenFromDb(statement.getLong(startIndex))"
        )
      }
      .withGeneratedSource("SqliteMagic_MutableLongKey_Dao.kt") {
        it.assertContains("if (!statement.isNull(startIndex)) this.id = statement.getLong(startIndex)")
      }
  }

  @Test
  fun `excludes auto-increment IDs from inserts and binds them for updates`() {
    compiler
      .compile(
        SourceFile.kotlin(
          name = "GeneratedIdModel.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.Table

            @Table
            data class GeneratedIdModel(
              @Id var id: Long = 0,
              val value: String
            )
          """
        )
      )
      .isOk()
      .assertGeneratedSources(
        "SqliteMagic_GeneratedIdModel_Dao.kt",
        "SqliteMagic_GeneratedIdModel_Adapter.kt"
      )
      .withGeneratedSource("SqliteMagic_GeneratedIdModel_Adapter.kt") { generatedSource ->
        generatedSource.assertContains(
          """INSERT%s INTO main.\"generated_id_model\" (\"value\") VALUES (?)""",
          """UPDATE%s main.\"generated_id_model\" SET \"value\"=? WHERE \"id\"=?""",
          "override fun assignGeneratedId(",
          "entity.id = rowId"
        )
        generatedSource.assertDoesNotContain("""INSERT%s INTO main.\"generated_id_model\" (\"id\",""")
      }
      .withGeneratedSource("SqliteMagic_GeneratedIdModel_Dao.kt") {
        it.assertContains(
          "bindToInsertStatement",
          "bindToUpdateStatement"
        )
      }
  }

  @Test
  fun `guards update null omission only with identity columns`() {
    compiler
      .compile(
        SourceFile.kotlin(
          name = "UpdateNullOmissionGuards.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.Table
            import com.siimkinks.sqlitemagic.annotation.Unique

            @Table
            data class UpdateNullOmissionGuards(
              @Id val id: Long,
              @Unique val identityValue: String,
              val nullableValue: String?,
              val regularValue: String,
              @Unique val nullableUniqueValue: String?
            )
          """
        )
      )
      .isOk()
      .assertGeneratedSources(
        "SqliteMagic_UpdateNullOmissionGuards_Dao.kt",
        "UpdateNullOmissionGuardsTable.kt"
      )
      .withGeneratedSource("UpdateNullOmissionGuardsTable.kt") {
        it.assertContains("""nullableColumn("nullable_unique_value", SqlType.STRING)""")
      }
      .withGeneratedSource("SqliteMagic_UpdateNullOmissionGuards_Dao.kt") {
        it.assertContains(
          "when (columnName)",
          """"id" ->""",
          "else -> {",
          """if (columnName != "identity_value")""",
          """values.putNotNull("nullable_value", entity.nullableValue)""",
          """values.putNotNull("nullable_unique_value", entity.nullableUniqueValue)""",
          """values.put("regular_value", entity.regularValue)"""
        )
      }
  }

  @Test
  fun `generates storage-aware binders parsers and Boolean columns`() {
    compiler
      .compile(
        SourceFile.kotlin(
          name = "StorageMatrix.kt",
          contents = """
            package $PACKAGE

            import com.siimkinks.sqlitemagic.annotation.Id
            import com.siimkinks.sqlitemagic.annotation.Table
            import com.siimkinks.sqlitemagic.annotation.Unique

            @Table
            data class StorageMatrix(
              @Id(autoIncrement = false) val id: Long,
              val primitiveBytes: ByteArray,
              val boxedBytes: Array<Byte>,
              val byte: Byte,
              val double: Double,
              val float: Float,
              val int: Int,
              val short: Short,
              val text: String,
              val nullableText: String?,
              val enabled: Boolean,
              val nullableEnabled: Boolean?,
              @Unique val uniqueEnabled: Boolean
            )
          """
        )
      )
      .isOk()
      .assertGeneratedSources(
        "SqliteMagic_StorageMatrix_Dao.kt",
        "StorageMatrixTable.kt"
      )
      .withGeneratedSource("SqliteMagic_StorageMatrix_Dao.kt") { generatedSource ->
        generatedSource.assertContains(
          "statement.bindLong(13, entity.id)",
          "statement.bindBlob",
          ".toByteArray()",
          "byteArrayOf",
          "statement.bindDouble",
          "statement.bindText",
          "statement.bindTextOrNull(9, entity.nullableText)",
          "statement.getBlob",
          "toTypedArray()",
          "statement.getFloat",
          "short = statement.getLong(startIndex + 7).toShort()",
          "enabled = statement.getBoolean(startIndex + 10)",
          "nullableEnabled = if (statement.isNull(startIndex + 11)) null else statement.getBoolean(startIndex + 11)",
          "uniqueEnabled = statement.getBoolean(startIndex + 12)",
          "statement.bindBoolean(10, entity.enabled)",
          "statement.bindBooleanOrNull(11, entity.nullableEnabled)",
          "statement.bindBoolean(12, entity.uniqueEnabled)"
        )
        generatedSource.assertDoesNotContain("BooleanTransformer.dbValueToObject")
      }
      .withGeneratedSource("StorageMatrixTable.kt") {
        it
          .assertContainsUnwrapped(
            "val ENABLED: Column<StorageMatrix, Boolean, Required, Boolean, Boolean, Required, Boolean>",
            "val NULLABLE_ENABLED: Column<StorageMatrix, Boolean, SqlNullable, Boolean?, Boolean?, SqlNullable, " +
                "Boolean?>",
            "val UNIQUE_ENABLED: UniqueColumn<StorageMatrix, Boolean, Required, Boolean, Boolean, Required, Boolean>",
            "val TEXT: Column<StorageMatrix, String, Required, String, String, Required, String>",
            "val NULLABLE_TEXT: Column<StorageMatrix, String, SqlNullable, String?, String?, SqlNullable, String?>",
            """uniqueColumn("id", SqlType.LONG)""",
            """column("primitive_bytes", SqlType.BYTE_ARRAY)""",
            """column("boxed_bytes", SqlType.BOXED_BYTE_ARRAY)""",
            """column("byte", SqlType.BYTE)""",
            """column("double", SqlType.DOUBLE)""",
            """column("float", SqlType.FLOAT)""",
            """column("int", SqlType.INT)""",
            """column("short", SqlType.SHORT)""",
            """column("text", SqlType.STRING)""",
            """nullableColumn("nullable_text", SqlType.STRING)""",
            """column("enabled", SqlType.BOOLEAN)""",
            """nullableColumn("nullable_enabled", SqlType.BOOLEAN)""",
            """uniqueColumn("unique_enabled", SqlType.BOOLEAN)"""
          )
          .assertDoesNotContain("selectedRead")
      }
  }

  private fun libraryBookSource() = SourceFile.kotlin(
    name = "LibraryBook.kt",
    contents = """
      package $PACKAGE

      import com.siimkinks.sqlitemagic.annotation.Column
      import com.siimkinks.sqlitemagic.annotation.Id
      import com.siimkinks.sqlitemagic.annotation.Table

      @Table("library_books")
      data class LibraryBook(
        @Id
        @Column("book_key")
        val id: String,
        @Column(
          value = "title_text",
          defaultValue = "'untitled'"
        )
        val title: String = "",
        val rating: Double = 0.0,
        val subtitle: String? = null,
        val cover: ByteArray = byteArrayOf()
      )
    """
  )
}
