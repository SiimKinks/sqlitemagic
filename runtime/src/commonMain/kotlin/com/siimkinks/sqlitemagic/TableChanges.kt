package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.CASCADE
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.NO_ACTION
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.RESTRICT
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.SET_DEFAULT
import com.siimkinks.sqlitemagic.annotation.ForeignKeyAction.SET_NULL
import com.siimkinks.sqlitemagic.internal.GeneratedForeignKey
import com.siimkinks.sqlitemagic.internal.MutableScatterMap
import com.siimkinks.sqlitemagic.internal.MutableScatterSet
import com.siimkinks.sqlitemagic.internal.ScatterSet

internal enum class TableEffect(
  val writes: Boolean = false,
  val changesKeys: Boolean = false,
  val deletes: Boolean = false,
  val replaces: Boolean = false
) {
  WRITE(writes = true),
  KEY_WRITE(
    writes = true,
    changesKeys = true
  ),
  DELETE(deletes = true),
  REPLACE(
    writes = true,
    deletes = true,
    replaces = true
  ),
  KEY_REPLACE(
    writes = true,
    changesKeys = true,
    deletes = true,
    replaces = true
  );

  val withKeyChanges
    get() = when (this) {
      WRITE -> KEY_WRITE
      REPLACE -> KEY_REPLACE
      else -> this
    }
}

internal class ReferencedTable {
  val foreignKeys = arrayListOf<GeneratedForeignKey>()
  val watchedColumns = MutableScatterSet<String>(initialCapacity = 0)
  var watchesEntityUpdates = false
    private set

  fun add(foreignKey: GeneratedForeignKey) {
    foreignKeys += foreignKey
    if (foreignKey.updatesOnUpdate) {
      foreignKey.referencedColumns.forEach(watchedColumns::add)
      watchesEntityUpdates = watchesEntityUpdates || foreignKey.isKeySetByEntityUpdates
    }
  }

  fun hasKeysChangedBy(assignedColumns: AssignedColumns) = watchedColumns.isNotEmpty() &&
      assignedColumns.changeKeysOf(this)
}

internal interface AssignedColumns {
  fun changeKeysOf(referenced: ReferencedTable): Boolean
}

internal object EntityUpdateColumns : AssignedColumns {
  override fun changeKeysOf(referenced: ReferencedTable) = referenced.watchesEntityUpdates
}

internal class ForeignKeyColumns(private val foreignKey: GeneratedForeignKey) : AssignedColumns {
  override fun changeKeysOf(referenced: ReferencedTable) = foreignKey.columns.any(referenced.watchedColumns::contains)
}

internal class TableChanges(
  val tables: Array<out String>,
  val effect: TableEffect,
  val assignedColumns: AssignedColumns? = null
)

internal class ReachedTables(
  private val foreignKeys: List<GeneratedForeignKey>,
  private val triggers: RegisteredTriggers
) {
  private val referencedTables = MutableScatterMap<String, ReferencedTable>().apply {
    foreignKeys.forEach { foreignKey ->
      val table = this[foreignKey.referencedTable]
          ?: ReferencedTable().also { this[foreignKey.referencedTable] = it }
      table.add(foreignKey)
    }
  }
  private val triggersByTable by lazy { triggers.compiled.groupBy(CompiledTrigger::table) }
  private val byEffect = TableEffect.entries.map { effect ->
    lazy { reachedTables(effect) }
  }
  private val changingUnreported = TableEffect.entries.map { effect ->
    lazy { tablesChangingUnreported(effect) }
  }

  fun get(
    table: String,
    effect: TableEffect,
    assignedColumns: AssignedColumns?
  ) = byEffect[
    effect
      .on(
        table = table,
        assignedColumns = assignedColumns
      )
      .ordinal
  ].value[table]

  fun mayChangeUnreported(table: String, effect: TableEffect) = table in changingUnreported[effect.ordinal].value

  fun updateMayBeIgnored(table: String) = triggers.compiled.any { trigger ->
    trigger.table == table && trigger.runsBeforeChange && trigger.event == TriggerEvent.UPDATE
  }

  fun changedIndirectly(
    table: String,
    effect: TableEffect,
    assignedColumns: AssignedColumns?
  ): ScatterSet<String> {
    val reach = Reach()
    reach.visit(
      table = table,
      effect = effect.on(
        table = table,
        assignedColumns = assignedColumns
      )
    )
    return reach.changedIndirectly
  }

  fun deletionReaches(table: String, writtenTables: Array<String>): Boolean {
    val reach = Reach()
    reach.visit(
      table = table,
      effect = TableEffect.DELETE
    )
    val deletedFrom = reach.deletedFrom
    return writtenTables.any(deletedFrom::contains) || foreignKeys.any {
      it.table in writtenTables && (it.referencedTable == table || it.referencedTable in deletedFrom)
    }
  }

  private fun TableEffect.on(table: String, assignedColumns: AssignedColumns?) = when {
    assignedColumns != null && referencedTables[table]?.hasKeysChangedBy(assignedColumns) == true -> withKeyChanges
    else -> this
  }

  private fun tablesChangingUnreported(effect: TableEffect) = MutableScatterSet<String>().apply {
    triggers.compiled.forEach { trigger ->
      if (trigger.runsBeforeChange && trigger.changes.isNotEmpty() && trigger.event.firesOn(effect)) {
        add(trigger.table)
      }
    }
  }

  private fun reachedTables(effect: TableEffect) = MutableScatterMap<String, ScatterSet<String>>().apply {
    fun reachFrom(table: String) {
      val reach = Reach()
      reach.visit(
        table = table,
        effect = effect
      )
      if (reach.tables.size > 1) {
        this[table] = reach.tables
      }
    }
    triggersByTable.keys.forEach(::reachFrom)
    if (effect.deletes || effect.changesKeys) {
      referencedTables.forEachKey { table ->
        if (table !in triggersByTable) {
          reachFrom(table)
        }
      }
    }
  }

  private inner class Reach {
    val tables = MutableScatterSet<String>()
    val changedIndirectly = MutableScatterSet<String>(initialCapacity = 0)
    val deletedFrom = MutableScatterSet<String>(initialCapacity = 0)
    private val visited = Array(TableEffect.entries.size) { MutableScatterSet<String>(initialCapacity = 0) }

    fun visit(table: String, effect: TableEffect) {
      if (tables.isNotEmpty()) {
        changedIndirectly.add(table)
        if (effect.deletes) {
          deletedFrom.add(table)
        }
      }
      if (!visited[effect.ordinal].add(table)) {
        return
      }
      tables.add(table)
      referencedTables[table]?.foreignKeys?.forEach { foreignKey ->
        if (effect.deletes && foreignKey.onDelete == CASCADE) {
          visit(
            table = foreignKey.table,
            effect = TableEffect.DELETE
          )
        }
        if (effect.deletes && foreignKey.updatesOnDelete || effect.changesKeys && foreignKey.updatesOnUpdate) {
          visit(
            table = foreignKey.table,
            effect = TableEffect.WRITE.on(
              table = foreignKey.table,
              assignedColumns = ForeignKeyColumns(foreignKey)
            )
          )
        }
      }
      triggersByTable[table]?.forEach { trigger ->
        if (trigger.event.firesOn(effect)) {
          trigger.changes.forEach { changes ->
            val reached = changes.effectWithin(effect)
            changes.tables.forEach { changed ->
              visit(
                table = changed,
                effect = reached.on(
                  table = changed,
                  assignedColumns = changes.assignedColumns
                )
              )
            }
          }
        }
      }
    }
  }
}

private val GeneratedForeignKey.updatesOnDelete
  get() = when (onDelete) {
    SET_NULL, SET_DEFAULT -> true
    NO_ACTION, RESTRICT, CASCADE -> false
  }

private val GeneratedForeignKey.updatesOnUpdate
  get() = when (onUpdate) {
    SET_NULL, SET_DEFAULT, CASCADE -> true
    NO_ACTION, RESTRICT -> false
  }

private fun TriggerEvent.firesOn(effect: TableEffect) = when (this) {
  TriggerEvent.DELETE -> effect.deletes
  TriggerEvent.INSERT, TriggerEvent.UPDATE -> effect.writes
}

private fun TableChanges.effectWithin(outer: TableEffect) = when {
  effect == TableEffect.WRITE && outer.replaces -> TableEffect.REPLACE
  else -> effect
}
