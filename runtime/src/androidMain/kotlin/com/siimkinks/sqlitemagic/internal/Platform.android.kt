package com.siimkinks.sqlitemagic.internal

import android.util.Log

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
