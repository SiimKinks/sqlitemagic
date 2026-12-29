package com.siimkinks.sqlitemagic.migration

internal fun interface MigrationScripts {
  fun open(resource: MigrationResource): MigrationScript?
}

internal class MigrationScript(
  val lines: Sequence<String>,
  private val source: AutoCloseable
) : AutoCloseable by source
