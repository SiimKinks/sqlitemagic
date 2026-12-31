package com.siimkinks.sqlitemagic.connection

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.internal.CursorWindowReads
import com.siimkinks.sqlitemagic.internal.MutableScatterMap
import com.siimkinks.sqlitemagic.internal.MutationResults
import com.siimkinks.sqlitemagic.internal.SnapshotReads
import kotlin.LazyThreadSafetyMode.NONE

internal class PooledConnection(
  val connection: SQLiteConnection,
  val driverPoolsConnections: Boolean = false,
  val reader: Boolean = false
) : AutoCloseable {
  private val readback = when (connection) {
    is MutationResults -> null
    else -> ReadbackMutationResults(connection)
  }
  val mutations: MutationResults = when {
    readback == null -> connection as MutationResults
    driverPoolsConnections -> PinnedMutationResults(
      pooled = this,
      results = readback
    )
    else -> readback
  }
  val copiesRowsIntoWindows by lazy(NONE) {
    driverPoolsConnections || withStatement("SELECT 1") { it is CursorWindowReads }
  }
  private val statements = MutableScatterMap<String, CachedStatement>()
  private var uses = 0L

  inline fun <T> withStatement(
    sql: String,
    cache: Boolean = true,
    block: (SQLiteStatement) -> T
  ): T {
    val cached = acquireStatement(
      sql = sql,
      cache = cache
    )
    val result = try {
      block(cached.statement)
    } catch (failure: Throwable) {
      releaseStatement(
        sql = sql,
        cached = cached,
        failed = true
      )
      throw failure
    }
    releaseStatement(
      sql = sql,
      cached = cached,
      failed = false
    )
    return result
  }

  fun acquireStatement(sql: String, cache: Boolean): CachedStatement {
    if (!cache) {
      return CachedStatement(
        statement = connection.prepare(sql),
        transient = true
      )
    }
    val cached = statements[sql]?.also { it.lastUse = ++uses }
    return when {
      cached == null -> CachedStatement(
        statement = connection.prepare(sql),
        transient = false
      ).also {
        it.lastUse = ++uses
        statements[sql] = it
        evictLeastRecentlyUsed()
      }
      cached.inUse -> CachedStatement(
        statement = connection.prepare(sql),
        transient = true
      )
      else -> cached.also { it.inUse = true }
    }
  }

  fun releaseStatement(
    sql: String,
    cached: CachedStatement,
    failed: Boolean
  ) {
    val statement = cached.statement
    when {
      cached.transient -> statement.close(quietly = failed)
      else -> try {
        statement.reset()
        statement.clearBindings()
        cached.inUse = false
      } catch (resetFailure: Throwable) {
        statements.remove(sql)
        statement.close(quietly = true)
        if (!failed) {
          throw resetFailure
        }
      }
    }
  }

  fun execute(sql: String) = withStatement(
    sql = sql,
    block = SQLiteStatement::step
  )

  inline fun <T> trackingChanges(
    tracked: Boolean,
    reported: (T) -> Boolean,
    onUnreported: () -> Unit,
    block: () -> T
  ) = when {
    tracked -> pinned {
      val before = mutations.totalChanges()
      block().also { result ->
        if (!reported(result) && mutations.totalChanges() != before) {
          onUnreported()
        }
      }
    }
    else -> block()
  }

  inline fun <T> pinned(block: () -> T): T {
    if (!driverPoolsConnections || connection.inTransaction()) {
      return block()
    }
    execute("BEGIN IMMEDIATE")
    val result = try {
      block()
    } catch (failure: Throwable) {
      rollbackQuietly(failure)
      throw failure
    }
    commit()
    return result
  }

  inline fun <T> inSnapshot(includesWriter: Boolean = false, block: () -> T): T {
    if (!beginSnapshot(includesWriter)) {
      return block()
    }
    val result = try {
      block()
    } catch (failure: Throwable) {
      try {
        endSnapshot()
      } catch (endFailure: Throwable) {
        failure.addSuppressed(endFailure)
      }
      throw failure
    }
    endSnapshot()
    return result
  }

  fun beginSnapshot(includesWriter: Boolean) = when {
    !reader && !includesWriter -> false
    reader && connection is SnapshotReads -> {
      connection.beginSnapshot()
      true
    }
    connection.inTransaction() -> false
    else -> {
      execute("BEGIN")
      true
    }
  }

  fun endSnapshot() = when {
    reader && connection is SnapshotReads -> connection.endSnapshot()
    else -> commit()
  }

  fun commit() {
    try {
      execute("COMMIT")
    } catch (failure: Throwable) {
      if (connection.inTransaction()) {
        rollbackQuietly(failure)
      }
      throw failure
    }
  }

  fun rollback() {
    if (!connection.inTransaction()) {
      return
    }
    try {
      execute("ROLLBACK")
    } catch (failure: Throwable) {
      if (connection.inTransaction()) {
        throw failure
      }
    }
  }

  fun rollbackQuietly(failure: Throwable) {
    try {
      rollback()
    } catch (rollbackFailure: Throwable) {
      failure.addSuppressed(rollbackFailure)
    }
  }

  private fun evictLeastRecentlyUsed() {
    if (statements.size <= STATEMENT_CACHE_SIZE) {
      return
    }
    var oldestSql: String? = null
    var oldestUse = Long.MAX_VALUE
    statements.forEach { sql, cached ->
      if (!cached.inUse && cached.lastUse < oldestUse) {
        oldestSql = sql
        oldestUse = cached.lastUse
      }
    }
    oldestSql
      ?.let(statements::remove)
      ?.statement
      ?.close(quietly = true)
  }

  override fun close() {
    statements.forEachValue { it.statement.close(quietly = true) }
    statements.clear()
    readback?.close()
    connection.close()
  }
}

internal class CachedStatement(
  val statement: SQLiteStatement,
  val transient: Boolean
) {
  var inUse = true
  var lastUse = 0L
}

internal fun AutoCloseable.close(quietly: Boolean) = when {
  quietly -> try {
    close()
  } catch (_: Exception) {
  }
  else -> close()
}

internal const val STATEMENT_CACHE_SIZE = 25
