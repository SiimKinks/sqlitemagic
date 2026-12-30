package com.siimkinks.sqlitemagic.sample

import android.app.Application
import com.siimkinks.sqlitemagic.sample.data.openTodoDatabase

class SampleApp : Application() {
  override fun onCreate() {
    super.onCreate()
    openTodoDatabase(this)
  }
}
