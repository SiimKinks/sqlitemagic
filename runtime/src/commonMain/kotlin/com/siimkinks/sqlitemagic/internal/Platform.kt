package com.siimkinks.sqlitemagic.internal

import androidx.sqlite.SQLiteException

@InternalSqliteMagicApi
expect interface Closeable : AutoCloseable

internal typealias SQLException = SQLiteException

@InternalSqliteMagicApi
expect abstract class StacklessException() : RuntimeException

internal expect annotation class WorkerThread()

internal expect object PlatformLog {
  fun debug(message: String)

  fun info(message: String)

  fun error(message: String, throwable: Throwable)
}

internal expect fun nanoTime(): Long

internal expect fun identityHashCode(value: Any?): Int

internal expect fun isLetterOrDigit(high: Char, low: Char): Boolean
