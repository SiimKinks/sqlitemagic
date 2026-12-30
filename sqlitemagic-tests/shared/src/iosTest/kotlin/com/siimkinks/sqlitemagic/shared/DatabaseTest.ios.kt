package com.siimkinks.sqlitemagic.shared

import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.builder
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

internal actual fun databaseIn(
  directory: String
) = SqliteMagic.builder(directory)

internal actual fun newDirectory() = NSTemporaryDirectory() + NSUUID().UUIDString
