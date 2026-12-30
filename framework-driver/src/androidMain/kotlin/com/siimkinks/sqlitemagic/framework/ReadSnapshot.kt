package com.siimkinks.sqlitemagic.framework

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement as FrameworkProgram

internal class ReadSnapshot(
  private val db: SQLiteDatabase,
  private val transaction: TransactionState
) {
  private var holders = 0
  private var beginProgram: FrameworkProgram? = null
  private var endProgram: FrameworkProgram? = null

  fun join() = when {
    holders > 0 -> {
      holders++
      true
    }
    else -> false
  }

  fun begin() = when {
    transaction.isOpen || !queryOnly() -> false
    else -> {
      open()
      true
    }
  }

  fun hold() {
    if (!join()) {
      open()
    }
  }

  fun end() {
    holders--
    if (holders == 0) {
      (endProgram ?: db
        .compileStatement(END_SNAPSHOT)
        .also { endProgram = it })
        .execute()
    }
  }

  fun close() {
    beginProgram?.close()
    beginProgram = null
    endProgram?.close()
    endProgram = null
  }

  private fun open() {
    (beginProgram ?: db
      .compileStatement(BEGIN_SNAPSHOT)
      .also { beginProgram = it })
      .execute()
    holders = 1
  }

  private fun queryOnly() = db
    .compileStatement(QUERY_ONLY)
    .use(FrameworkProgram::simpleQueryForLong) == 1L
}

private const val QUERY_ONLY = "PRAGMA query_only"
private const val BEGIN_SNAPSHOT = "SAVEPOINT read_snapshot"
private const val END_SNAPSHOT = "RELEASE read_snapshot"
