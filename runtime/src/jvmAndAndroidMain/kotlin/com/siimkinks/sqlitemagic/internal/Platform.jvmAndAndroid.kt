package com.siimkinks.sqlitemagic.internal

actual typealias Closeable = java.io.Closeable

@InternalSqliteMagicApi
actual abstract class StacklessException actual constructor() : RuntimeException(null, null, false, false)

internal actual fun nanoTime() = System.nanoTime()

internal actual fun identityHashCode(value: Any?) = System.identityHashCode(value)

internal actual fun isLetterOrDigit(high: Char, low: Char) = Character.isLetterOrDigit(Character.toCodePoint(high, low))
