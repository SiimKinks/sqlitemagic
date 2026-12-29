package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.siimkinks.sqlitemagic.internal.SqlUtil
import com.siimkinks.sqlitemagic.internal.SqlUtil.quoteSqlIdentifier
import com.siimkinks.sqlitemagic.internal.SqliteSchema
import com.siimkinks.sqlitemagic.internal.SqliteSchema.MAIN
import com.siimkinks.sqlitemagic.internal.SqliteSchema.TEMPORARY

internal class RegisteredTriggers(private val definitions: List<TriggerDefinition> = emptyList()) {
  val compiled by lazy { definitions.map(TriggerDefinition::compile) }

  private val creationOrder by lazy { compiled.asReversed().groupBy(CompiledTrigger::schema) }

  val isEmpty get() = definitions.isEmpty()

  fun synchronize(connection: SQLiteConnection) {
    if (!isStored(connection)) {
      SqlUtil.inTransaction(connection) {
        if (!isStored(connection)) {
          drop(connection)
          create(connection)
        }
      }
    }
  }

  fun drop(connection: SQLiteConnection, schema: SqliteSchema = MAIN) = storedTriggers(
    connection = connection,
    schema = schema
  )
    .filter(StoredObject::isRegistered)
    .forEach { it.drop(connection) }

  fun create(connection: SQLiteConnection, schema: SqliteSchema = MAIN) {
    val triggers = creationOrder[schema] ?: return
    triggers.forEach { trigger ->
      namingTrigger(trigger.name) {
        connection.createTrigger(
          sql = trigger.sql,
          schema = schema
        )
      }
    }
    if (schema == MAIN) {
      storedTriggers(
        connection = connection,
        schema = schema
      )
        .fullTextTriggers()
        .forEach { trigger ->
          trigger.drop(connection)
          connection.createTrigger(
            sql = trigger.sql,
            schema = schema
          )
        }
    }
  }

  inline fun <T> suspended(connection: SQLiteConnection, block: () -> T): T {
    if (isEmpty) {
      return block()
    }
    SqliteSchema.entries.forEach { schema ->
      drop(
        connection = connection,
        schema = schema
      )
    }
    return block().also {
      SqliteSchema.entries.forEach { schema ->
        create(
          connection = connection,
          schema = schema
        )
      }
    }
  }

  private fun isStored(connection: SQLiteConnection): Boolean {
    val stored = storedTriggers(
      connection = connection,
      schema = MAIN
    )
    val registered = stored.filter(StoredObject::isRegistered)
    return registered.map(StoredObject::sql) == creationOrder[MAIN].orEmpty().map(CompiledTrigger::sql) &&
        (registered.isEmpty() || stored.fullTextTriggers().all { it.position > registered.last().position })
  }
}

private class StoredObject(
  val position: Int,
  val schema: SqliteSchema,
  val type: String,
  val name: String,
  val sql: String
) {
  val isTrigger get() = type == "trigger"

  val isRegistered get() = isTrigger && sql.startsWith(triggerSqlPrefix(name))

  fun drop(connection: SQLiteConnection) =
    connection.execSQL("DROP TRIGGER ${schema.qualifier}.${quoteSqlIdentifier(name)}")
}

private fun storedTriggers(connection: SQLiteConnection, schema: SqliteSchema) = connection
  .prepare(
    when (schema) {
      MAIN -> "SELECT $STORED_TRIGGERS main.sqlite_master $IN_CREATION_ORDER"
      TEMPORARY -> "SELECT $STORED_TRIGGERS sqlite_temp_master $IN_CREATION_ORDER"
    }
  )
  .use { statement ->
    buildList {
      while (statement.step()) {
        add(
          StoredObject(
            position = size,
            schema = schema,
            type = statement.getText(0),
            name = statement.getText(1),
            sql = statement.getText(2)
          )
        )
      }
    }
  }

private fun List<StoredObject>.fullTextTriggers(): List<StoredObject> {
  val names = this
    .filterNot(StoredObject::isTrigger)
    .flatMapTo(HashSet()) { table -> FULL_TEXT_TRIGGER_SUFFIXES.map { suffix -> table.name + suffix } }
  return filter { it.isTrigger && !it.isRegistered && it.name in names }
}

private fun SQLiteConnection.createTrigger(sql: String, schema: SqliteSchema) =
  execSQL("$CREATE_TRIGGER${schema.qualifier}.${sql.removePrefix(CREATE_TRIGGER)}")

private const val STORED_TRIGGERS = "type, name, sql FROM"
private const val IN_CREATION_ORDER =
  "WHERE type = 'trigger' OR type = 'table' AND sql LIKE 'CREATE VIRTUAL TABLE%' ORDER BY rowid"
private val FULL_TEXT_TRIGGER_SUFFIXES = listOf("_ai", "_ad", "_au")
