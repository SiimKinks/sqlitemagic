package com.siimkinks.sqlitemagic

import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.internal.LeaseOwner
import com.siimkinks.sqlitemagic.internal.LogUtil
import com.siimkinks.sqlitemagic.internal.UNKNOWN_ROW_COUNT
import com.siimkinks.sqlitemagic.internal.WriterWait
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.kotlin.mock
import java.util.Locale
import java.util.concurrent.CancellationException
import kotlin.concurrent.thread

internal class LogUtilTest {
  @Test
  fun `debug and error messages reach the custom logger only while logging is enabled`() {
    withLogger(loggingEnabled = false) { logger ->
      val error = IllegalStateException("database closed")
      var evaluated = 0

      LogUtil.logDebug {
        evaluated++
        "skipped"
      }
      LogUtil.logError(error) {
        evaluated++
        "skipped"
      }
      SqliteMagic.loggingEnabled = true
      LogUtil.logDebug { "UPDATE affected 3 rows" }
      LogUtil.logError(error) { "failed UPDATE on row 7" }

      assertThat(evaluated).isEqualTo(0)
      assertThat(logger.events)
        .containsExactly(
          LoggedMessage(
            level = LogLevel.DEBUG,
            message = "UPDATE affected 3 rows"
          ),
          LoggedMessage(
            level = LogLevel.ERROR,
            message = "failed UPDATE on row 7",
            throwable = error
          )
        )
        .inOrder()
    }
  }

  @Test
  fun `failures are logged and rethrown while cancellations and writer waits pass unlogged`() {
    withLogger(loggingEnabled = true) { logger ->
      val failure = IllegalStateException("boom")
      val cancellation = CancellationException()
      val writerWait = WriterWait(
        pool = mock(),
        owner = LeaseOwner(
          thread = null,
          sharedPool = null
        ),
        suspends = true
      )

      assertThat(
        listOf(failure, cancellation, writerWait).map { exception ->
          assertThrows(Exception::class.java) {
            LogUtil.loggingFailure(message = "Operation failed") { throw exception }
          }
        }
      ).containsExactly(failure, cancellation, writerWait).inOrder()
      assertThat(logger.events).containsExactly(
        LoggedMessage(
          level = LogLevel.ERROR,
          message = "Operation failed",
          throwable = failure
        )
      )
    }
  }

  @Test
  fun `statement messages have the same time and row count text in every locale`() {
    val messages = mapOf(
      (49_999L to UNKNOWN_ROW_COUNT) to "QUERY 0.0ms: SELECT 1",
      (50_000L to 0) to "QUERY 0.1ms, 0 rows: SELECT 1",
      (3_449_999L to 1) to "QUERY 3.4ms, 1 row: SELECT 1",
      (1_234_560_000L to 2) to "QUERY 1234.6ms, 2 rows: SELECT 1"
    )
    val formatLocale = Locale.getDefault(Locale.Category.FORMAT)
    Locale.setDefault(Locale.Category.FORMAT, Locale.GERMANY)
    try {
      withLogger(loggingEnabled = true) { logger ->
        thread {
          messages.keys.forEach { (nanos, rowCount) ->
            LogUtil.logStatement(
              label = "QUERY",
              sql = "SELECT 1",
              rowCount = rowCount,
              nanos = nanos
            )
          }
        }.join()

        assertThat(logger.events.map(LoggedMessage::message))
          .containsExactlyElementsIn(messages.values)
          .inOrder()
      }
    } finally {
      Locale.setDefault(Locale.Category.FORMAT, formatLocale)
    }
  }
}
