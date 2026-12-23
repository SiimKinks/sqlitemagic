package com.siimkinks.sqlitemagic

import androidx.annotation.CheckResult
import androidx.sqlite.SQLiteDriver
import com.siimkinks.sqlitemagic.TableEffect.DELETE
import com.siimkinks.sqlitemagic.TableEffect.REPLACE
import com.siimkinks.sqlitemagic.TableEffect.WRITE
import com.siimkinks.sqlitemagic.connection.ConnectionOptions
import com.siimkinks.sqlitemagic.connection.ConnectionPool
import com.siimkinks.sqlitemagic.connection.ConnectionPool.TransactionLevel
import com.siimkinks.sqlitemagic.connection.PooledConnection
import com.siimkinks.sqlitemagic.internal.AdapterSettingKey
import com.siimkinks.sqlitemagic.internal.LogUtil.logDebug
import com.siimkinks.sqlitemagic.internal.LogUtil.logInfo
import com.siimkinks.sqlitemagic.internal.MutableScatterMap
import com.siimkinks.sqlitemagic.internal.MutableScatterSet
import com.siimkinks.sqlitemagic.internal.ScatterMap
import com.siimkinks.sqlitemagic.internal.ScatterSet
import java.util.concurrent.TimeUnit

/**
 * Note: some parts are forked from [sqlbrite](https://github.com/square/sqlbrite) and
 * modified to extend functionality and improvements.
 */
internal class DbConnectionImpl(
  private val database: GeneratedDatabase,
  schema: DatabaseSchema,
  driver: SQLiteDriver,
  private val fileName: String,
  options: ConnectionOptions,
  private val adapterSettings: ScatterMap<AdapterSettingKey<*>, Any>,
  private val triggers: RegisteredTriggers
) : DbConnection {
  val pool = ConnectionPool(
    driver = driver,
    fileName = fileName,
    options = options,
    schema = schema
  )

  val tableObservers = TableObservers()

  private val transactionHandle = object : Transaction {
    override fun markSuccessful() {
      logDebug { "TXN SUCCESS ${pool.transaction}" }
      pool.setTransactionSuccessful()
    }

    override fun yieldIfContendedSafely() = pool.yieldIfContended(sleepMillis = 0)

    override fun yieldIfContendedSafely(
      sleepAmount: Long,
      sleepUnit: TimeUnit
    ) = pool.yieldIfContended(sleepMillis = sleepUnit.toMillis(sleepAmount))

    override fun end() {
      val transaction = pool.transactionToEnd()
      logDebug { "TXN END $transaction" }
      val committed = notifyingOnFailure(
        notify = {
          if (transaction.committedByYield) {
            sendChangedTables(transaction)
          }
        },
        block = pool::endTransaction
      )
      if (committed) {
        sendChangedTables(transaction)
      }
    }

    override fun close() = end()
  }

  private inner class NestedTransaction(private val level: TransactionLevel) : Transaction {
    override fun markSuccessful() {
      logDebug { "TXN SUCCESS $level" }
      pool.setNestedTransactionSuccessful(level)
    }

    override fun yieldIfContendedSafely() = pool.yieldIfContended(sleepMillis = 0)

    override fun yieldIfContendedSafely(
      sleepAmount: Long,
      sleepUnit: TimeUnit
    ) = pool.yieldIfContended(sleepMillis = sleepUnit.toMillis(sleepAmount))

    override fun end() {
      logDebug { "TXN END $level" }
      pool.endNestedTransaction(level)
    }

    override fun close() = end()
  }

  private val cascadeTables = MutableScatterMap<String, Array<String>>().also(database::collectCascadeTables)

  private val triggeredTables = when {
    triggers.isEmpty -> null
    else -> ReachedTables(
      cascadeTables = cascadeTables,
      triggers = triggers
    )
  }

  private val submoduleEntitySql = database.submoduleNames?.let(::createSubmoduleEntitySql)
  private val mainEntitySql = createEntitySql("")

  private fun createSubmoduleEntitySql(submoduleNames: Array<String>) =
    MutableScatterMap<String, Array<EntitySql>>(submoduleNames.size).apply {
      for (submoduleName in submoduleNames) {
        this[submoduleName] = createEntitySql(submoduleName)
      }
    }

  private fun createEntitySql(moduleName: String) = Array(
    size = database.getNrOfTables(moduleName),
    init = { EntitySql() }
  )

  override fun close() {
    if (!tableObservers.close()) {
      return
    }
    pool.close()
    logInfo("Closed database [name=$fileName]")
  }

  @CheckResult
  override fun newTransaction(): Transaction {
    val nested = pool.beginTransaction()
    logDebug { "TXN BEGIN ${nested ?: pool.transaction}" }
    return when (nested) {
      null -> transactionHandle
      else -> NestedTransaction(nested)
    }
  }

  fun <T> atomically(
    operation: () -> T,
    keep: (T) -> Boolean
  ) = when {
    pool.inTransaction -> pool.savepoint(
      operation = operation,
      keep = keep
    )
    else -> newTransaction().let { transaction ->
      try {
        operation().also { result ->
          if (keep(result)) {
            transaction.markSuccessful()
          }
        }
      } finally {
        transaction.end()
      }
    }
  }

  override fun clearData() = newTransaction().use { transaction ->
    sendChangedTables(
      write { pooled ->
        triggers.suspended(pooled.connection) { database.clearData(pooled.connection) }
      }
    )
    transaction.markSuccessful()
  }

  val hasActiveTransaction get() = pool.inTransaction

  val isClosed get() = tableObservers.isClosed

  inline fun <T> read(
    requiresWriter: Boolean,
    rows: Boolean = false,
    block: (PooledConnection) -> T
  ) = pool.read(
    requiresWriter = requiresWriter,
    rows = rows,
    block = block
  )

  inline fun <T> write(block: (PooledConnection) -> T) = pool.write(block)

  @Suppress("UNCHECKED_CAST")
  fun <V : Any> adapterSetting(key: AdapterSettingKey<V>) = adapterSettings[key] as V?

  fun ensureNotInTransaction() = check(!hasActiveTransaction) {
    "Cannot subscribe to observable query in a transaction."
  }

  fun entitySql(
    moduleName: String?,
    tablePosition: Int
  ) = when (moduleName) {
    null -> mainEntitySql
    else -> checkNotNull(submoduleEntitySql?.get(moduleName)) {
      "Submodule $moduleName is not part of this database"
    }
  }[tablePosition]

  fun sendTableTrigger(table: String, effect: TableEffect = WRITE) =
      when (val changed = effect.changedTables(table)) {
        null -> sendChangedTable(table)
        else -> sendChangedTables(changed)
      }

  fun sendTableTriggers(tables: Array<out String>, effect: TableEffect = WRITE) {
    when {
      tables.size == 1 -> sendTableTrigger(
        table = tables[0],
        effect = effect
      )
      tables.none { effect.changedTables(it) != null } -> sendChangedTables(tables)
      else -> if (
        !pool.queueChanges {
          it.addChangedTables(
            tables = tables,
            effect = effect
          )
        }
      ) {
        val changed = MutableScatterSet<String>().apply {
          addChangedTables(
            tables = tables,
            effect = effect
          )
        }
        logDebug { "TRIGGER $changed" }
        tableObservers.publish(changed)
      }
    }
  }

  private fun MutableScatterSet<String>.addChangedTables(
    tables: Array<out String>,
    effect: TableEffect
  ) = tables.forEach { table ->
    when (val changed = effect.changedTables(table)) {
      null -> add(table)
      else -> addAll(changed)
    }
  }

  fun mayChangeUnreported(table: String, effect: TableEffect) = triggeredTables != null &&
      triggeredTables.mayChangeUnreported(
        table = table,
        effect = effect
      )

  fun mayChangeUnreported(tables: Array<out String>, effect: TableEffect) = tables.any { table ->
    mayChangeUnreported(
      table = table,
      effect = effect
    )
  }

  private fun TableEffect.changedTables(table: String) = when {
    triggeredTables != null -> triggeredTables[table, this]
    this == DELETE || this == REPLACE -> cascadeTables[table]
    else -> null
  }

  private fun sendChangedTable(table: String) {
    if (!pool.queueChanges { it.add(table) }) {
      logDebug { "TRIGGER [$table]" }
      tableObservers.publish(table)
    }
  }

  private fun sendChangedTables(tables: Array<out String>) {
    if (tables.isNotEmpty() && !pool.queueChanges { it.addAll(tables) }) {
      logDebug { "TRIGGER ${tables.contentToString()}" }
      tableObservers.publish(tables)
    }
  }

  private fun sendChangedTables(transaction: TransactionLevel) {
    if (transaction.changedTables.isNotEmpty()) {
      sendChangedTables(transaction.changedTables)
    }
  }

  private fun sendChangedTables(tables: ScatterSet<String>) {
    if (!pool.queueChanges { it.addAll(tables) }) {
      logDebug { "TRIGGER $tables" }
      tableObservers.publish(tables)
    }
  }
}

internal fun DbConnectionImpl?.orDefault() = this ?: SqliteMagic.defaultDbConnection
