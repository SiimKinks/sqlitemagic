package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.TableEffect.DECLARED
import com.siimkinks.sqlitemagic.TableEffect.DELETE
import com.siimkinks.sqlitemagic.TableEffect.REPLACE
import com.siimkinks.sqlitemagic.TableEffect.WRITE
import com.siimkinks.sqlitemagic.internal.MutableOrderedScatterSet
import com.siimkinks.sqlitemagic.internal.MutableScatterMap
import com.siimkinks.sqlitemagic.internal.MutableScatterSet
import com.siimkinks.sqlitemagic.internal.ScatterMap
import com.siimkinks.sqlitemagic.internal.toTypedArray

internal enum class TableEffect {
  WRITE,
  DELETE,
  REPLACE,
  DECLARED
}

internal class TableChanges(
  val tables: Array<out String>,
  val effect: TableEffect
)

internal class ReachedTables(
  private val cascadeTables: ScatterMap<String, Array<String>>,
  private val triggers: RegisteredTriggers
) {
  private val byEffect by lazy { STATEMENT_EFFECTS.map(::reachedTables) }
  private val changingUnreported by lazy { STATEMENT_EFFECTS.map(::tablesChangingUnreported) }

  operator fun get(table: String, effect: TableEffect) = byEffect[effect.statementEffect.ordinal][table]

  fun mayChangeUnreported(table: String, effect: TableEffect) =
      table in changingUnreported[effect.statementEffect.ordinal]

  private fun tablesChangingUnreported(effect: TableEffect) = MutableScatterSet<String>().apply {
    triggers.compiled.forEach { trigger ->
      if (trigger.runsBeforeChange && trigger.changes.isNotEmpty() && trigger.event.firesOn(effect)) {
        add(trigger.table)
      }
    }
  }

  private fun reachedTables(effect: TableEffect) = MutableScatterMap<String, Array<String>>().apply {
    val compiled = triggers.compiled
    fun reachFrom(table: String) {
      if (!containsKey(table)) {
        this[table] = Reach(compiled)
          .apply {
            visit(
              table = table,
              effect = effect
            )
          }
          .tables
          .toTypedArray()
      }
    }
    compiled.forEach { reachFrom(it.table) }
    cascadeTables.forEachKey(::reachFrom)
  }

  private inner class Reach(private val triggers: List<CompiledTrigger>) {
    val tables = MutableOrderedScatterSet<String>()
    private val visited = Array(DECLARED.ordinal) { MutableScatterSet<String>() }

    fun visit(table: String, effect: TableEffect) {
      if (!visited[effect.ordinal].add(table)) {
        return
      }
      tables.add(table)
      if (effect != WRITE) {
        cascadeTables[table]?.forEach { cascaded ->
          if (cascaded != table) {
            visit(
              table = cascaded,
              effect = DELETE
            )
          }
        }
      }
      triggers.forEach { trigger ->
        if (trigger.table == table && trigger.event.firesOn(effect)) {
          trigger.changes.forEach { changes ->
            val reached = changes.effectWithin(effect)
            changes.tables.forEach { changed ->
              visit(
                table = changed,
                effect = reached
              )
            }
          }
        }
      }
    }
  }
}

private val STATEMENT_EFFECTS = arrayOf(WRITE, DELETE, REPLACE)

private val TableEffect.statementEffect
  get() = when (this) {
    DECLARED -> REPLACE
    else -> this
  }

private fun TriggerEvent.firesOn(effect: TableEffect) = when (effect) {
  WRITE -> this != TriggerEvent.DELETE
  DELETE -> this == TriggerEvent.DELETE
  else -> true
}

private fun TableChanges.effectWithin(outer: TableEffect) = when {
  effect == DECLARED || effect == WRITE && outer == REPLACE -> REPLACE
  else -> effect
}
