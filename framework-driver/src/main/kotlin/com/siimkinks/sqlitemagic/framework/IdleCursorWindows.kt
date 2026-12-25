package com.siimkinks.sqlitemagic.framework

import android.database.CursorWindow

private const val MAX_IDLE_WINDOWS = 2

internal class IdleCursorWindows {
  private val windows = ArrayList<CursorWindow>(MAX_IDLE_WINDOWS)

  fun take() = windows.removeLastOrNull()

  fun release(returned: CursorWindow) {
    when {
      windows.size < MAX_IDLE_WINDOWS -> windows += returned
      else -> returned.close()
    }
  }

  fun close() {
    windows.forEach(CursorWindow::close)
    windows.clear()
  }
}
