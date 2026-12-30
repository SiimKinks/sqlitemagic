package com.siimkinks.sqlitemagic.sample.data

import android.app.Application
import com.siimkinks.sqlitemagic.SqliteMagic

fun openTodoDatabase(
  application: Application
) = openTodoDatabase(SqliteMagic.builder(application))
