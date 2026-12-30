package com.siimkinks.sqlitemagic

import android.util.Log
import com.siimkinks.sqlitemagic.internal.LogUtil
import org.junit.Test
import org.mockito.Mockito.mockStatic

internal class PlatformLogTest {
  @Test
  fun `messages keep their Android levels, tag, prefix and throwable`() {
    val logger = DefaultLogger()
    val error = IllegalArgumentException("invalid query")
    mockStatic(Log::class.java).use { androidLog ->
      logger.logDebug("debug")
      logger.logError(
        message = "failure",
        throwable = error
      )
      LogUtil.logInfo("progress 50%")

      androidLog.verify { Log.d("SqliteMagic", "DATABASE: debug") }
      androidLog.verify { Log.e("SqliteMagic", "DATABASE: failure", error) }
      androidLog.verify { Log.i("SqliteMagic", "progress 50%") }
      androidLog.verifyNoMoreInteractions()
    }
  }
}
