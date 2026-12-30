package com.siimkinks.sqlitemagic

import androidx.annotation.CheckResult
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.staticCFunction
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.posix.atexit

@OptIn(ExperimentalForeignApi::class)
private val testDirectories: String = "${NSTemporaryDirectory()}sqlitemagic-${NSUUID().UUIDString}"
  .also { atexit(staticCFunction(::deleteTestDirectories)) }

@CheckResult
actual fun SqliteMagic.testBuilder() = builder("$testDirectories/test-${NSUUID().UUIDString}")

@OptIn(ExperimentalForeignApi::class)
private fun deleteTestDirectories() {
  NSFileManager.defaultManager.removeItemAtPath(
    path = testDirectories,
    error = null
  )
}
