package com.siimkinks.sqlitemagic

/** Unit of the sleep in [Transaction.yieldIfContendedSafely]: `java.util.concurrent.TimeUnit` on Android. */
expect enum class SleepUnit {
  NANOSECONDS,
  MICROSECONDS,
  MILLISECONDS,
  SECONDS,
  MINUTES,
  HOURS,
  DAYS
}

internal expect fun SleepUnit.millis(amount: Long): Long
