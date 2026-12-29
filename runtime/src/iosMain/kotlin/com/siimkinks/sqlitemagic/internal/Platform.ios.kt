package com.siimkinks.sqlitemagic.internal

import androidx.sqlite.SQLiteException
import platform.Foundation.NSCharacterSet
import platform.Foundation.NSLog
import platform.posix.CLOCK_UPTIME_RAW
import platform.posix.clock_gettime_nsec_np
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.identityHashCode as nativeIdentityHashCode

@InternalSqliteMagicApi
actual interface Closeable : AutoCloseable

actual typealias SQLException = SQLiteException

@InternalSqliteMagicApi
actual abstract class StacklessException actual constructor() : RuntimeException()

internal actual annotation class WorkerThread

internal actual object PlatformLog {
  actual fun debug(message: String) = info(message)

  actual fun info(message: String) = NSLog(
    "$TAG_SQLITE_MAGIC: $message".replace(
      oldValue = "%",
      newValue = "%%"
    )
  )

  actual fun error(message: String, throwable: Throwable) = info("$message\n${throwable.stackTraceToString()}")
}

internal actual fun nanoTime() = clock_gettime_nsec_np(CLOCK_UPTIME_RAW.toUInt()).toLong()

@OptIn(ExperimentalNativeApi::class)
internal actual fun identityHashCode(value: Any?) = value.nativeIdentityHashCode()

@OptIn(ExperimentalNativeApi::class)
internal actual fun isLetterOrDigit(high: Char, low: Char): Boolean {
  val codePoint = Char
    .toCodePoint(
      high = high,
      low = low
    )
    .toUInt()
  return NSCharacterSet.decimalDigitCharacterSet.longCharacterIsMember(codePoint) ||
      NSCharacterSet.letterCharacterSet.longCharacterIsMember(codePoint) &&
      !NSCharacterSet.nonBaseCharacterSet.longCharacterIsMember(codePoint)
}
