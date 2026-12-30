package com.siimkinks.sqlitemagic.internal

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.siimkinks.sqlitemagic.GeneratedViewResolver
import com.siimkinks.sqlitemagic.internal.LogUtil.logDebug
import com.siimkinks.sqlitemagic.internal.LogUtil.loggingFailure

@InternalSqliteMagicApi
object SqlUtil {
  fun createSchema(
    connection: SQLiteConnection,
    schema: GeneratedSchema,
    temporary: Boolean
  ) = inTransaction(connection) {
    logDebug {
      when {
        temporary -> "Creating temporary tables"
        else -> "Creating tables"
      }
    }
    schema.createSchemaTables(
      connection = connection,
      temporary = temporary
    )
    createSchemaViews(
      connection = connection,
      schema = schema,
      temporary = temporary,
      message = "Creating views"
    )
    logDebug { "Creating indexes" }
    schema.createSchemaIndexes(
      connection = connection,
      temporary = temporary
    )
  }

  fun migrateViews(
    connection: SQLiteConnection,
    schema: GeneratedSchema
  ) = loggingFailure(message = "Error while migrating views") {
    createSchemaViews(
      connection = connection,
      schema = schema,
      temporary = false,
      message = "Migrating views"
    )
  }

  fun clearData(
    connection: SQLiteConnection,
    schema: GeneratedSchema,
    tableCount: Int
  ) = inTransaction(connection) {
    logDebug { "Clearing data" }
    MutableScatterSet<String>(tableCount).also {
      schema.clearTables(
        connection = connection,
        changedTables = it
      )
    }
  }

  internal fun createViews(
    connection: SQLiteConnection,
    views: Collection<GeneratedView>,
    temporary: Boolean
  ) = GeneratedViewResolver(views)
    .resolve(temporary = temporary)
    .forEach {
      createViewSql(
        connection = connection,
        view = it
      )
    }

  internal fun synchronizeViews(
    connection: SQLiteConnection,
    views: Collection<GeneratedView>
  ) {
    if (views.all(GeneratedView::temporary)) return
    val storedSql = MutableScatterMap<String, String>(views.size)
    connection
      .prepare("SELECT name, sql FROM main.sqlite_master WHERE type = 'view'")
      .use { statement ->
        while (statement.step()) {
          storedSql[statement.getText(0)] = statement.getText(1)
        }
      }
    val changedViews = GeneratedViewResolver(views)
      .resolve(temporary = false)
      .filter { storedSql[it.viewName] != "CREATE VIEW ${it.namedDefinition()}".trimEnd() }
    if (changedViews.isNotEmpty()) {
      inTransaction(connection) {
        logDebug { "Recreating changed views" }
        changedViews.forEach {
          connection.execSQL("DROP VIEW IF EXISTS main.${quoteSqlIdentifier(it.viewName)}")
          createViewSql(
            connection = connection,
            view = it
          )
        }
      }
    }
  }

  private fun createSchemaViews(
    connection: SQLiteConnection,
    schema: GeneratedSchema,
    temporary: Boolean,
    message: String
  ) {
    val views = buildList { schema.collectGeneratedViews(this) }
    if (views.isNotEmpty()) {
      logDebug { message }
      createViews(
        connection = connection,
        views = views,
        temporary = temporary
      )
    }
  }

  internal inline fun <T> inTransaction(
    connection: SQLiteConnection,
    block: () -> T
  ) = loggingFailure(message = "Error while executing db transaction") {
    when {
      connection.inTransaction() -> block()
      else -> {
        connection.execSQL("BEGIN IMMEDIATE")
        try {
          block().also { connection.execSQL("COMMIT") }
        } catch (failure: Throwable) {
          if (connection.inTransaction()) {
            try {
              connection.execSQL("ROLLBACK")
            } catch (rollbackFailure: Throwable) {
              failure.addSuppressed(rollbackFailure)
            }
          }
          throw failure
        }
      }
    }
  }

  private fun createViewSql(connection: SQLiteConnection, view: GeneratedView) {
    val create = when {
      view.temporary -> "CREATE TEMPORARY VIEW"
      else -> "CREATE VIEW"
    }
    connection.execSQL("$create IF NOT EXISTS ${view.namedDefinition()}")
  }

  private fun GeneratedView.namedDefinition() = "${quoteSqlIdentifier(viewName)} AS ${definition.sql}"

  internal fun quoteSqlIdentifier(name: String) = buildString(capacity = name.length + 2) {
    appendQuotedSqlIdentifier(name)
  }
}

internal fun StringBuilder.appendQuotedSqlIdentifier(name: String) = apply {
  append('"')
  when {
    name.indexOf('"') < 0 -> append(name)
    else -> for (character in name) {
      if (character == '"') {
        append('"')
      }
      append(character)
    }
  }
  append('"')
}
