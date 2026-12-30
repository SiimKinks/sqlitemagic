package com.siimkinks.sqlitemagic

import java.io.File
import java.util.UUID

private val testDirectories = File(System.getProperty("java.io.tmpdir"), "sqlitemagic-${UUID.randomUUID()}")
  .also { directory ->
    Runtime
      .getRuntime()
      .addShutdownHook(Thread(directory::deleteRecursively))
  }

internal fun newTestDirectory() = testDirectories
  .resolve("test-${UUID.randomUUID()}")
  .also(File::mkdirs)
