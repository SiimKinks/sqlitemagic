package com.siimkinks.sqlitemagic

import kotlin.time.DurationUnit
import kotlin.time.toDuration

/** Unit of the sleep in [Transaction.yieldIfContendedSafely]. */
actual enum class SleepUnit(internal val unit: DurationUnit) {
  NANOSECONDS(DurationUnit.NANOSECONDS),
  MICROSECONDS(DurationUnit.MICROSECONDS),
  MILLISECONDS(DurationUnit.MILLISECONDS),
  SECONDS(DurationUnit.SECONDS),
  MINUTES(DurationUnit.MINUTES),
  HOURS(DurationUnit.HOURS),
  DAYS(DurationUnit.DAYS)
}

internal actual fun SleepUnit.millis(amount: Long) = amount
  .toDuration(unit)
  .inWholeMilliseconds
