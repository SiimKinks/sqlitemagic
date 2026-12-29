package com.siimkinks.sqlitemagic

import androidx.annotation.IntDef
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_ABORT
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_FAIL
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_IGNORE
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_NONE
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_REPLACE
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_ROLLBACK

/** How SQLite resolves a constraint conflict. The values equal Android's `SQLiteDatabase.CONFLICT_*` constants. */
@IntDef(
  CONFLICT_ABORT,
  CONFLICT_FAIL,
  CONFLICT_IGNORE,
  CONFLICT_NONE,
  CONFLICT_REPLACE,
  CONFLICT_ROLLBACK
)
@Retention(AnnotationRetention.SOURCE)
annotation class ConflictAlgorithm {
  companion object {
    /** Use the conflict algorithm of the constraint, which is ABORT by default. */
    const val CONFLICT_NONE = 0

    /** Fail the statement and roll back the transaction. */
    const val CONFLICT_ROLLBACK = 1

    /** Fail the statement and undo its changes. */
    const val CONFLICT_ABORT = 2

    /** Fail the statement and keep the changes it made before the conflict. */
    const val CONFLICT_FAIL = 3

    /** Skip the row that conflicts. */
    const val CONFLICT_IGNORE = 4

    /** Delete the rows that conflict with the new row. */
    const val CONFLICT_REPLACE = 5

    val CONFLICT_VALUES = arrayOf("", " OR ROLLBACK", " OR ABORT", " OR FAIL", " OR IGNORE", " OR REPLACE")
  }
}
