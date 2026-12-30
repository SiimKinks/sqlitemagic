package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.siimkinks.sqlitemagic.connection.SchemaCallback
import com.siimkinks.sqlitemagic.internal.LogUtil.logDebug
import com.siimkinks.sqlitemagic.internal.SqlUtil
import com.siimkinks.sqlitemagic.internal.SqliteSchema.TEMPORARY
import com.siimkinks.sqlitemagic.migration.MigrationPlanner
import com.siimkinks.sqlitemagic.migration.MigrationScriptExecutor
import com.siimkinks.sqlitemagic.migration.MigrationScripts

internal class DatabaseSchema(
  private val scripts: MigrationScripts,
  private val database: GeneratedDatabase,
  private val downgrader: DbDowngrader,
  private val triggers: RegisteredTriggers,
  override val version: Int = database.dbVersion,
  private val isDebug: Boolean = database.isDebug
) : SchemaCallback {
  override val recreatesOnDowngrade get() = downgrader is DefaultDbDowngrader

  override fun applyDefaultPragmas(connection: SQLiteConnection) {
    if (!triggers.isEmpty) {
      connection.execSQL("PRAGMA recursive_triggers = ON")
    }
  }

  override fun applySchemaPragmas(connection: SQLiteConnection) = database.applySchemaPragmas(connection)

  override fun create(connection: SQLiteConnection) {
    database.createSchema(connection)
    triggers.create(connection)
  }

  override fun upgrade(
    connection: SQLiteConnection,
    oldVersion: Int,
    newVersion: Int
  ) {
    logDebug { "Executing upgrade scripts" }
    triggers.drop(connection)
    val plan = MigrationPlanner.plan(
      fromVersion = oldVersion,
      toVersion = newVersion,
      submoduleNames = database
        .submoduleNames
        ?.asList()
        .orEmpty()
    )
    MigrationScriptExecutor(
      scripts = scripts,
      connection = connection
    )
      .execute(
        plan = plan,
        createTargetViews = { database.migrateViews(connection) },
        onScript = { resource -> logDebug { "Executing script ${resource.name}" } }
      )
    triggers.create(connection)
  }

  override fun downgrade(
    connection: SQLiteConnection,
    oldVersion: Int,
    newVersion: Int
  ) {
    triggers.drop(connection)
    downgrader.onDowngrade(
      connection = connection,
      oldVersion = oldVersion,
      newVersion = newVersion
    )
    triggers.create(connection)
  }

  override fun open(connection: SQLiteConnection) {
    if (isDebug) {
      SqlUtil.synchronizeViews(
        connection = connection,
        views = buildList(database::collectGeneratedViews)
      )
    }
    triggers.synchronize(connection)
    database.createTemporarySchema(connection)
    triggers.create(
      connection = connection,
      schema = TEMPORARY
    )
  }
}
