package com.siimkinks.sqlitemagic

import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.internal.LogUtil
import org.junit.Test
import java.util.logging.Handler
import java.util.logging.Level.INFO
import java.util.logging.Level.SEVERE
import java.util.logging.LogRecord
import java.util.logging.Logger as JavaLogger

internal class PlatformLogTest {
  @Test
  fun `messages keep their prefix and throwable in the system logger`() {
    val records = mutableListOf<LogRecord>()
    val handler = object : Handler() {
      override fun publish(record: LogRecord) {
        records += record
      }

      override fun flush() = Unit

      override fun close() = Unit
    }
    val systemLogger = JavaLogger.getLogger("SqliteMagic")
    val logger = DefaultLogger()
    val error = IllegalArgumentException("invalid query")
    systemLogger.addHandler(handler)
    try {
      logger.logDebug("debug")
      logger.logError(
        message = "failure",
        throwable = error
      )
      LogUtil.logInfo("progress {0}")
    } finally {
      systemLogger.removeHandler(handler)
    }

    assertThat(records.map { Triple(it.level, it.message, it.thrown) })
      .containsExactly(
        Triple(INFO, "DATABASE: debug", null),
        Triple(SEVERE, "DATABASE: failure", error),
        Triple(INFO, "progress {0}", null)
      )
      .inOrder()
  }
}
