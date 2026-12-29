package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.internal.PlatformLog

private const val TAG_DATABASE = "DATABASE: "

/** The default logger implementation. */
open class DefaultLogger : Logger {
  override fun logDebug(message: String) {
    PlatformLog.debug(TAG_DATABASE + message)
  }

  override fun logError(message: String, throwable: Throwable) {
    PlatformLog.error(
      message = TAG_DATABASE + message,
      throwable = throwable
    )
  }
}
