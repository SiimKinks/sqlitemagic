package com.siimkinks.sqlitemagic.utils

import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_SHARED
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_STRUCTURE_INPUT_DIRS
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessor.Companion.OPTION_STRUCTURE_OUTPUT_DIR
import java.io.File
import java.nio.file.Path

fun stagingOptions(
  structureOutputDirectory: Path,
  structureInputDirectories: List<Path> = emptyList(),
  isShared: Boolean = false
) = mapOf(
  OPTION_STRUCTURE_OUTPUT_DIR to structureOutputDirectory.toString(),
  OPTION_STRUCTURE_INPUT_DIRS to structureInputDirectories.joinToString(separator = File.pathSeparator),
  OPTION_SHARED to isShared.toString()
)
