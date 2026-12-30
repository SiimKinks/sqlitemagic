package com.siimkinks.sqlitemagic.shared

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver

internal actual fun newDriver(): SQLiteDriver = BundledSQLiteDriver()
