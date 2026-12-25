package com.siimkinks.sqlitemagic.framework

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import com.siimkinks.sqlitemagic.internal.MutationResults
import com.siimkinks.sqlitemagic.internal.SnapshotReads
import android.database.sqlite.SQLiteStatement as FrameworkProgram

internal class FrameworkSQLiteConnection(
  private val db: SQLiteDatabase
) : SQLiteConnection, MutationResults, SnapshotReads {
  private val idleWindows = IdleCursorWindows()
  private val transaction = TransactionState(db)
  private val readSnapshot = ReadSnapshot(
    db = db,
    transaction = transaction
  )
  private var changes: FrameworkProgram? = null
  private var totalChanges: FrameworkProgram? = null

  override fun prepare(sql: String): SQLiteStatement = FrameworkSQLiteStatement(
    db = db,
    sql = sql,
    idleWindows = idleWindows,
    readSnapshot = readSnapshot,
    transaction = transaction
  )

  override fun inTransaction() = transaction.isOpen

  override fun beginSnapshot() = readSnapshot.hold()

  override fun endSnapshot() = readSnapshot.end()

  override fun close() {
    idleWindows.close()
    readSnapshot.close()
    changes?.close()
    changes = null
    totalChanges?.close()
    totalChanges = null
    db.close()
  }

  override fun executeInsert(statement: SQLiteStatement) = (statement as FrameworkSQLiteStatement)
    .executeInsert()
    .takeIf { it != -1L || changes() > 0L }

  override fun executeUpdateDelete(statement: SQLiteStatement) =
    (statement as FrameworkSQLiteStatement).executeUpdateDelete()

  override fun totalChanges() = (totalChanges ?: db
    .compileStatement("SELECT total_changes()")
    .also { totalChanges = it })
    .simpleQueryForLong()

  private fun changes() = (changes ?: db
    .compileStatement("SELECT changes()")
    .also { changes = it })
    .simpleQueryForLong()
}
