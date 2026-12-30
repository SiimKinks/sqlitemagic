package com.siimkinks.sqlitemagic.shared

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.NativeSQLiteDriver

internal actual fun newDriver(): SQLiteDriver = NativeSQLiteDriver()
