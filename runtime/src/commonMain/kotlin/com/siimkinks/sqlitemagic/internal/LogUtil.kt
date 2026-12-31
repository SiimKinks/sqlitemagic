package com.siimkinks.sqlitemagic.internal

import com.siimkinks.sqlitemagic.SqliteMagic
import kotlin.coroutines.cancellation.CancellationException

internal const val TAG_SQLITE_MAGIC = "SqliteMagic"
internal const val UNKNOWN_ROW_COUNT = -1

internal object LogUtil {
  fun logInfo(message: String) {
    PlatformLog.info(message)
  }

  inline fun logDebug(message: () -> String) {
    if (SqliteMagic.loggingEnabled) {
      SqliteMagic.logger?.logDebug(message())
    }
  }

  inline fun logError(exception: Throwable, message: () -> String) {
    if (SqliteMagic.loggingEnabled) {
      SqliteMagic.logger?.logError(
        message = message(),
        throwable = exception
      )
    }
  }

  inline fun <T> loggingStatement(
    label: String,
    sql: String,
    rowCount: (T) -> Int,
    block: () -> T
  ): T {
    val start = when {
      SqliteMagic.loggingEnabled -> nanoTime()
      else -> 0L
    }
    val result = block()
    if (start != 0L) {
      logStatement(
        label = label,
        sql = sql,
        rowCount = rowCount(result),
        nanos = nanoTime() - start
      )
    }
    return result
  }

  fun logStatement(
    label: String,
    sql: String,
    rowCount: Int,
    nanos: Long
  ) = logDebug {
    val tenths = (nanos + 50_000) / 100_000
    val rows = when (rowCount) {
      UNKNOWN_ROW_COUNT -> ""
      1 -> ", 1 row"
      else -> ", $rowCount rows"
    }
    "$label ${tenths / 10}.${tenths % 10}ms$rows: $sql"
  }

  inline fun <T> loggingFailure(message: String, block: () -> T): T = try {
    block()
  } catch (exception: CancellationException) {
    throw exception
  } catch (wait: WriterWait) {
    throw wait
  } catch (exception: Exception) {
    logError(exception) { message }
    throw exception
  }
}
