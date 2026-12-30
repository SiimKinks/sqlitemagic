package com.siimkinks.sqlitemagic.shared

import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

internal actual fun databaseIn(directory: String) = databaseBuilder(directory)

internal actual fun newDirectory() = NSTemporaryDirectory() + NSUUID().UUIDString
