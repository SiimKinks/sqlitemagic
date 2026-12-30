package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.CASCADE
import com.siimkinks.sqlitemagic.fulltext.FullTextIndexElement
import com.siimkinks.sqlitemagic.index.IndexElement
import com.siimkinks.sqlitemagic.internal.SqliteSchema.MAIN
import com.siimkinks.sqlitemagic.internal.SqliteSchema.TEMPORARY
import com.siimkinks.sqlitemagic.migration.SchemaForeignKey
import com.siimkinks.sqlitemagic.model.ColumnElement
import com.siimkinks.sqlitemagic.model.TableElement
import com.siimkinks.sqlitemagic.model.schemaSql
import com.siimkinks.sqlitemagic.view.ViewElement
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.Serializable

@Serializable
internal data class ColumnStructure(
  val id: Boolean = false,
  val autoIncrement: Boolean = false,
  val name: String = "",
  val onDeleteCascade: Boolean = false,
  val sqlType: String = "",
  val schema: String = "",
  val notNull: Boolean = false,
  val notNullDefault: String? = null,
  @EncodeDefault(NEVER)
  val transformedImplicitDefault: Boolean = false,
  @EncodeDefault(NEVER)
  val rowId: Boolean = false
) {
  val requiresValue get() = notNull && notNullDefault == null

  companion object {
    fun from(column: ColumnElement) = with(column) {
      val notNullDefault = schemaDefaultValue?.takeIf { declaresNotNull && !it.equals("NULL", ignoreCase = true) }
      ColumnStructure(
        id = isId,
        autoIncrement = id?.isAutoIncrement == true,
        name = columnName,
        onDeleteCascade = foreignKeys.any { it.onDelete == CASCADE },
        sqlType = sqlStorageType.affinity.name,
        schema = schemaSql(),
        notNull = declaresNotNull,
        notNullDefault = notNullDefault,
        transformedImplicitDefault = notNullDefault != null && transformer != null && !hasExplicitDefault,
        rowId = isRowId
      )
    }
  }
}

@Serializable
internal data class TableStructure(
  val name: String = "",
  val schema: String = "",
  val columns: List<ColumnStructure> = emptyList()
) {
  val foreignKeys by lazy { SchemaForeignKey.readAll(schema) }

  companion object {
    fun from(table: TableElement) = with(table) {
      val columns = allColumns.map(transform = ColumnStructure::from)
      TableStructure(
        name = tableName,
        schema = schemaSql(
          columnSchemas = columns.map(ColumnStructure::schema)
        ),
        columns = columns
      )
    }
  }
}

@Serializable
internal data class IndexStructure(
  val name: String = "",
  val indexSql: String = "",
  val forTable: String = ""
) {
  companion object {
    fun from(index: IndexElement) = IndexStructure(
      name = index.name,
      indexSql = index.createSql(),
      forTable = index.tableName
    )
  }
}

@Serializable
internal data class FullTextIndexStructure(
  val name: String = "",
  val forTable: String = "",
  val tableSql: String = "",
  val triggers: Map<String, String> = emptyMap(),
  val shadowTables: List<String> = emptyList(),
  @EncodeDefault(NEVER)
  val fillSql: String = ""
) {
  companion object {
    fun from(index: FullTextIndexElement) = FullTextIndexStructure(
      name = index.name,
      forTable = index.tableName,
      tableSql = index.createTableSql(),
      triggers = index.triggerSqlByName(),
      shadowTables = index.shadowTableNames,
      fillSql = index.fillSql().orEmpty()
    )
  }
}

@Serializable
internal data class ViewStructure(
  val name: String = "",
  val moduleName: String? = null
)

@Serializable
internal data class DatabaseStructure(
  val tables: Map<String, TableStructure> = emptyMap(),
  val indices: Map<String, IndexStructure> = emptyMap(),
  val temporaryTables: Map<String, TableStructure> = emptyMap(),
  val temporaryIndices: Map<String, IndexStructure> = emptyMap(),
  val views: Map<String, ViewStructure> = emptyMap(),
  val temporaryViews: Map<String, ViewStructure> = emptyMap(),
  @EncodeDefault(NEVER)
  val fullTextIndices: Map<String, FullTextIndexStructure> = emptyMap()
) {
  val hasTemporaryObjects
    get() = temporaryTables.isNotEmpty() || temporaryIndices.isNotEmpty() || temporaryViews.isNotEmpty()

  companion object {
    internal fun from(
      orderedTables: CreationOrderedTables,
      indexes: Iterable<IndexElement> = emptyList(),
      views: Iterable<ViewElement> = emptyList()
    ) = with(orderedTables) {
      val orderedIndexes = sortedIndexes(indexes)
      val orderedViews = views.sortedBy(ViewElement::declarationOrder)
      DatabaseStructure(
        tables = persistent.associateByTo(
          destination = linkedMapOf(),
          keySelector = TableElement::tableName,
          valueTransform = TableStructure::from
        ),
        indices = orderedIndexes
          .filter { it.schema == MAIN }
          .associateByTo(
            destination = linkedMapOf(),
            keySelector = IndexElement::name,
            valueTransform = IndexStructure::from
          ),
        temporaryTables = temporary.associateByTo(
          destination = linkedMapOf(),
          keySelector = TableElement::tableName,
          valueTransform = TableStructure::from
        ),
        temporaryIndices = orderedIndexes
          .filter { it.schema == TEMPORARY }
          .associateByTo(
            destination = linkedMapOf(),
            keySelector = IndexElement::name,
            valueTransform = IndexStructure::from
          ),
        views = orderedViews
          .filter { it.schema == MAIN }
          .associate { view ->
            view.viewName to ViewStructure(
              name = view.viewName,
              moduleName = view.moduleName
            )
          },
        temporaryViews = orderedViews
          .filter { it.schema == TEMPORARY }
          .associate { view ->
            view.viewName to ViewStructure(
              name = view.viewName,
              moduleName = view.moduleName
            )
          },
        fullTextIndices = persistent
          .flatMap(TableElement::fullTextIndexes)
          .associateByTo(
            destination = linkedMapOf(),
            keySelector = FullTextIndexElement::name,
            valueTransform = FullTextIndexStructure::from
          )
      )
    }
  }

  fun persistentOnly() = DatabaseStructure(
    tables = tables,
    indices = indices,
    views = views,
    fullTextIndices = fullTextIndices
  )

  operator fun plus(other: DatabaseStructure) = DatabaseStructure(
    tables = LinkedHashMap(tables).apply { putAll(other.tables) },
    indices = LinkedHashMap(indices).apply { putAll(other.indices) },
    temporaryTables = LinkedHashMap(temporaryTables).apply { putAll(other.temporaryTables) },
    temporaryIndices = LinkedHashMap(temporaryIndices).apply { putAll(other.temporaryIndices) },
    views = LinkedHashMap(views).apply { putAll(other.views) },
    temporaryViews = LinkedHashMap(temporaryViews).apply { putAll(other.temporaryViews) },
    fullTextIndices = LinkedHashMap(fullTextIndices).apply { putAll(other.fullTextIndices) }
  )
}

internal fun aggregateStructures(
  structures: List<DatabaseStructure>
): DatabaseStructure {
  val tables = linkedMapOf<String, TableStructure>()
  val indices = linkedMapOf<String, IndexStructure>()
  val temporaryTables = linkedMapOf<String, TableStructure>()
  val temporaryIndices = linkedMapOf<String, IndexStructure>()
  val views = linkedMapOf<String, ViewStructure>()
  val temporaryViews = linkedMapOf<String, ViewStructure>()
  val fullTextIndices = linkedMapOf<String, FullTextIndexStructure>()
  structures.forEach { structure ->
    tables.putAll(structure.tables)
    indices.putAll(structure.indices)
    temporaryTables.putAll(structure.temporaryTables)
    temporaryIndices.putAll(structure.temporaryIndices)
    views.putAll(structure.views)
    temporaryViews.putAll(structure.temporaryViews)
    fullTextIndices.putAll(structure.fullTextIndices)
  }
  return DatabaseStructure(
    tables = tables,
    indices = indices,
    temporaryTables = temporaryTables,
    temporaryIndices = temporaryIndices,
    views = views,
    temporaryViews = temporaryViews,
    fullTextIndices = fullTextIndices
  )
}
