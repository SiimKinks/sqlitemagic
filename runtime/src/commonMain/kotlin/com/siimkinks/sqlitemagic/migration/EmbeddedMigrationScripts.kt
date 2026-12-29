package com.siimkinks.sqlitemagic.migration

import com.siimkinks.sqlitemagic.GeneratedDatabase

internal class EmbeddedMigrationScripts(
  private val database: GeneratedDatabase,
  private val isDebug: Boolean,
  private val fallback: MigrationScripts
) : MigrationScripts {
  override fun open(resource: MigrationResource) = database
    .migrationScript(
      name = resource.name,
      isDebug = isDebug
    )
    ?.let { lines ->
      MigrationScript(
        lines = lines.asSequence(),
        source = AutoCloseable {}
      )
    }
    ?: fallback.open(resource)
}
