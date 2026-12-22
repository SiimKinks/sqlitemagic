package com.siimkinks.sqlitemagic.incremental

import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.siimkinks.sqlitemagic.SqliteMagicSymbolProcessorProvider
import java.util.ServiceLoader

internal fun ClassLoader.hasOtherProcessors() = ServiceLoader
  .load(SymbolProcessorProvider::class.java, this)
  .stream()
  .anyMatch { it.type() != SqliteMagicSymbolProcessorProvider::class.java }
