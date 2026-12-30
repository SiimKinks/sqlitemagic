package com.siimkinks.sqlitemagic.internal

import java.lang.System.Logger.Level.ERROR
import java.lang.System.Logger.Level.INFO

internal actual annotation class WorkerThread

internal actual object PlatformLog {
  private val logger = System.getLogger(TAG_SQLITE_MAGIC)

  actual fun debug(message: String) = info(message)

  actual fun info(message: String) = logger.log(INFO, message)

  actual fun error(message: String, throwable: Throwable) = logger.log(ERROR, message, throwable)
}
