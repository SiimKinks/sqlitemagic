package com.siimkinks.sqlitemagic.internal

import android.util.Log

actual typealias Closeable = java.io.Closeable

actual typealias SQLException = android.database.SQLException

@InternalSqliteMagicApi
actual abstract class StacklessException actual constructor() : RuntimeException(null, null, false, false)

internal actual typealias WorkerThread = androidx.annotation.WorkerThread

internal actual object PlatformLog {
  actual fun debug(message: String) {
    Log.d(TAG_SQLITE_MAGIC, message)
  }

  actual fun info(message: String) {
    Log.i(TAG_SQLITE_MAGIC, message)
  }

  actual fun error(message: String, throwable: Throwable) {
    Log.e(TAG_SQLITE_MAGIC, message, throwable)
  }
}

internal actual fun nanoTime() = System.nanoTime()

internal actual fun identityHashCode(value: Any?) = System.identityHashCode(value)

internal actual fun isLetterOrDigit(high: Char, low: Char) = Character.isLetterOrDigit(Character.toCodePoint(high, low))
