package com.siimkinks.sqlitemagic.internal

import android.util.Log

internal actual typealias WorkerThread = androidx.annotation.WorkerThread

internal actual object PlatformLog {
  var usesConsole = false

  actual fun debug(message: String) {
    when {
      usesConsole -> println(message)
      else -> Log.d(TAG_SQLITE_MAGIC, message)
    }
  }

  actual fun info(message: String) {
    when {
      usesConsole -> println(message)
      else -> Log.i(TAG_SQLITE_MAGIC, message)
    }
  }

  actual fun error(message: String, throwable: Throwable) {
    when {
      usesConsole -> println("$message\n${throwable.stackTraceToString()}")
      else -> Log.e(TAG_SQLITE_MAGIC, message, throwable)
    }
  }
}
