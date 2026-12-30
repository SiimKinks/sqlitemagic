package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.CompilerOptions
import java.io.File

internal fun databaseState(options: CompilerOptions) =
  (options.structureInputDirectories + listOfNotNull(options.structureOutputDirectory))
    .flatMap { directory ->
      File(directory)
        .listFiles(File::isFile)
        .orEmpty()
        .sortedBy(File::getName)
    }
    .map { "${it.path}\n${it.readText()}" }
