package com.siimkinks.sqlitemagic

import java.util.concurrent.TimeUnit

actual typealias SleepUnit = TimeUnit

internal actual fun SleepUnit.millis(amount: Long) = toMillis(amount)
