package com.siimkinks.sqlitemagic.manager

import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.index.mockSqliteIdentifier
import com.siimkinks.sqlitemagic.index.mockSqliteSchemaIdentity
import com.siimkinks.sqlitemagic.internal.SqliteSchema
import com.siimkinks.sqlitemagic.internal.SqliteSchema.MAIN
import com.siimkinks.sqlitemagic.internal.SqliteSchema.TEMPORARY
import com.siimkinks.sqlitemagic.view.mockViewElement
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

internal class DatabaseStructureTest {
  @TempDir
  lateinit var temporaryDirectory: Path

  @Test
  fun `round trips temporary objects, view names and module ownership`() {
    val structure = DatabaseStructure(
      temporaryTables = mapOf(
        "temporary_items" to TableStructure(name = "temporary_items")
      ),
      temporaryIndices = mapOf(
        "temporary_name_index" to IndexStructure(
          name = "temporary_name_index",
          indexSql = "CREATE INDEX temporary_name_index ON temporary_items (name)",
          forTable = "temporary_items"
        )
      ),
      views = mapOf(
        "Raw.View" to ViewStructure(
          name = "Raw.View",
          moduleName = "Reports"
        )
      ),
      temporaryViews = mapOf(
        "Current.View" to ViewStructure(name = "Current.View")
      )
    )

    assertThat(
      DatabaseStructureJson.read(
        DatabaseStructureJson.write(structure)
      )
    ).isEqualTo(structure)
  }

  @Test
  fun `writes the transformed implicit default and row ID flags only when they are set`() {
    val structure = DatabaseStructure(
      tables = mapOf(
        "books" to TableStructure(
          name = "books",
          columns = listOf(
            ColumnStructure(name = "title"),
            ColumnStructure(
              name = "status",
              transformedImplicitDefault = true
            ),
            ColumnStructure(
              name = "row_id",
              rowId = true
            )
          )
        )
      )
    )
    val json = DatabaseStructureJson.write(structure)

    assertThat(
      listOf("transformedImplicitDefault", "rowId").map { json.split(it).size - 1 } to
          DatabaseStructureJson.read(json)
    ).isEqualTo(listOf(1, 1) to structure)
  }

  @Test
  fun `writes full-text indexes only when the schema has one`() {
    val withIndex = DatabaseStructure(
      fullTextIndices = mapOf(
        "books_fts" to FullTextIndexStructure(
          name = "books_fts",
          forTable = "books",
          tableSql = "CREATE VIRTUAL TABLE books_fts USING fts5(title, content='books')",
          triggers = mapOf("books_fts_ai" to "CREATE TRIGGER books_fts_ai AFTER INSERT ON books BEGIN SELECT 1; END"),
          shadowTables = listOf("books_fts_data", "books_fts_idx", "books_fts_docsize", "books_fts_config")
        )
      )
    )
    val structures = listOf(DatabaseStructure(), withIndex)

    assertThat(
      structures.map { DatabaseStructureJson.write(it).contains("fullTextIndices") } to
          structures.map { DatabaseStructureJson.read(DatabaseStructureJson.write(it)) }
    ).isEqualTo(listOf(false, true) to structures)
  }

  @Test
  fun `compares schemas ignoring identifier quotes and spacing but not their case or meaning`() {
    fun structure(
      columnSchemas: List<String>,
      create: String = """CREATE TABLE IF NOT EXISTS "order" """,
      notNullGroup: Boolean = false
    ) = DatabaseStructure(
      tables = mapOf(
        "order" to TableStructure(
          name = "order",
          schema = "$create(${columnSchemas.joinToString()})",
          columns = listOf("id", "group", "parent").zip(columnSchemas) { name, columnSchema ->
            ColumnStructure(
              name = name,
              schema = columnSchema,
              onDeleteCascade = "CASCADE" in columnSchema,
              notNull = notNullGroup && name == "group"
            )
          }
        )
      )
    )

    val quotedColumns = listOf(
      """"id" INTEGER PRIMARY KEY""",
      """"group" TEXT DEFAULT 'References a(b)'""",
      """"parent" INTEGER REFERENCES "select"("id") ON DELETE CASCADE"""
    )
    val cases = mapOf(
      "unquoted identifiers" to structure(
        columnSchemas = listOf(
          "id INTEGER PRIMARY KEY",
          "group TEXT DEFAULT 'References a(b)'",
          "parent INTEGER REFERENCES select(id) ON DELETE CASCADE"
        ),
        create = "CREATE TABLE IF NOT EXISTS order "
      ),
      "other quotes and spacing" to structure(
        columnSchemas = listOf(
          "`id`  INTEGER PRIMARY KEY",
          "[group] TEXT DEFAULT 'References a(b)'",
          "parent INTEGER REFERENCES [select] ( `id` ) ON DELETE CASCADE"
        ),
        create = "CREATE TABLE IF NOT EXISTS [order]"
      ),
      "different referenced table case" to structure(
        columnSchemas = quotedColumns.dropLast(1) + """"parent" INTEGER REFERENCES "Select"("id") ON DELETE CASCADE"""
      ),
      "different string literal" to structure(
        columnSchemas = quotedColumns.map {
          it.replace(
            oldValue = "References",
            newValue = "references"
          )
        }
      ),
      "different referenced table" to structure(
        columnSchemas = quotedColumns.dropLast(1) + """"parent" INTEGER REFERENCES "other"("id") ON DELETE CASCADE"""
      ),
      "different column metadata" to structure(
        columnSchemas = quotedColumns,
        notNullGroup = true
      )
    )

    assertThat(cases.mapValues { (_, structure) -> structure.sameSchemaAs(structure(columnSchemas = quotedColumns)) })
      .isEqualTo(
        mapOf(
          "unquoted identifiers" to true,
          "other quotes and spacing" to true,
          "different referenced table case" to false,
          "different string literal" to false,
          "different referenced table" to false,
          "different column metadata" to false
        )
      )
  }

  @Test
  fun `constructs views deterministically by declaration order and namespace`() {
    val views = listOf(
      mockView(
        name = "late_view",
        schema = MAIN,
        declarationOrder = 20,
        moduleName = "Reports"
      ),
      mockView(
        name = "temporary_view",
        schema = TEMPORARY,
        declarationOrder = 5,
        moduleName = null
      ),
      mockView(
        name = "early_view",
        schema = MAIN,
        declarationOrder = 1,
        moduleName = null
      )
    )

    val structure = DatabaseStructure.from(
      orderedTables = CreationOrderedTables.from(emptyList()),
      views = views
    )

    assertThat(structure.views)
      .containsExactly(
        "early_view",
        ViewStructure(name = "early_view"),
        "late_view",
        ViewStructure(
          name = "late_view",
          moduleName = "Reports"
        )
      )
      .inOrder()
    assertThat(structure.temporaryViews)
      .containsExactly(
        "temporary_view",
        ViewStructure(name = "temporary_view")
      )
  }

  @Test
  fun `combines structures without mutating either input`() {
    val main = DatabaseStructure(
      tables = mapOf("main" to TableStructure(name = "main")),
      temporaryTables = mapOf("main_temp" to TableStructure(name = "main_temp")),
      views = mapOf(
        "main_view" to ViewStructure(name = "main_view")
      ),
      temporaryViews = mapOf(
        "main_temp_view" to ViewStructure(name = "main_temp_view")
      )
    )
    val feature = DatabaseStructure(
      tables = mapOf("feature" to TableStructure(name = "feature")),
      indices = mapOf("feature_index" to IndexStructure(name = "feature_index")),
      temporaryIndices = mapOf("feature_temp_index" to IndexStructure(name = "feature_temp_index")),
      views = mapOf(
        "feature_view" to ViewStructure(
          name = "feature_view",
          moduleName = "Feature"
        )
      ),
      temporaryViews = mapOf(
        "feature_temp_view" to ViewStructure(
          name = "feature_temp_view",
          moduleName = "Feature"
        )
      )
    )

    assertThat(main + feature).isEqualTo(
      DatabaseStructure(
        tables = mapOf(
          "main" to TableStructure(name = "main"),
          "feature" to TableStructure(name = "feature")
        ),
        indices = mapOf(
          "feature_index" to IndexStructure(name = "feature_index")
        ),
        temporaryTables = mapOf(
          "main_temp" to TableStructure(name = "main_temp")
        ),
        temporaryIndices = mapOf(
          "feature_temp_index" to IndexStructure(name = "feature_temp_index")
        ),
        views = mapOf(
          "main_view" to ViewStructure(name = "main_view"),
          "feature_view" to ViewStructure(
            name = "feature_view",
            moduleName = "Feature"
          )
        ),
        temporaryViews = mapOf(
          "main_temp_view" to ViewStructure(name = "main_temp_view"),
          "feature_temp_view" to ViewStructure(
            name = "feature_temp_view",
            moduleName = "Feature"
          )
        )
      )
    )
    assertThat(main).isEqualTo(
      DatabaseStructure(
        tables = mapOf("main" to TableStructure(name = "main")),
        temporaryTables = mapOf("main_temp" to TableStructure(name = "main_temp")),
        views = mapOf(
          "main_view" to ViewStructure(name = "main_view")
        ),
        temporaryViews = mapOf(
          "main_temp_view" to ViewStructure(name = "main_temp_view")
        )
      )
    )
    assertThat(feature).isEqualTo(
      DatabaseStructure(
        tables = mapOf("feature" to TableStructure(name = "feature")),
        indices = mapOf("feature_index" to IndexStructure(name = "feature_index")),
        temporaryIndices = mapOf("feature_temp_index" to IndexStructure(name = "feature_temp_index")),
        views = mapOf(
          "feature_view" to ViewStructure(
            name = "feature_view",
            moduleName = "Feature"
          )
        ),
        temporaryViews = mapOf(
          "feature_temp_view" to ViewStructure(
            name = "feature_temp_view",
            moduleName = "Feature"
          )
        )
      )
    )
  }

  @Test
  fun `persistentOnly strips temporary views`() {
    val structure = DatabaseStructure(
      views = mapOf(
        "persistent_view" to ViewStructure(
          name = "persistent_view",
          moduleName = "Reports"
        )
      ),
      temporaryViews = mapOf(
        "temporary_view" to ViewStructure(
          name = "temporary_view",
          moduleName = "Reports"
        )
      )
    )

    assertThat(structure.persistentOnly()).isEqualTo(
      DatabaseStructure(
        views = mapOf(
          "persistent_view" to ViewStructure(
            name = "persistent_view",
            moduleName = "Reports"
          )
        )
      )
    )
  }

  private fun mockView(
    name: String,
    schema: SqliteSchema,
    declarationOrder: Int,
    moduleName: String?
  ) = mockViewElement(
    identity = mockSqliteSchemaIdentity(
      schema = schema,
      identifier = mockSqliteIdentifier(rawName = name)
    ),
    declarationOrder = declarationOrder,
    moduleName = moduleName
  )
}
