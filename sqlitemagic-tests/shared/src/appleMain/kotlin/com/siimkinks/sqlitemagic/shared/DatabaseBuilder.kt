package com.siimkinks.sqlitemagic.shared

import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.builder

internal fun databaseBuilder(directory: String) = SqliteMagic.builder(directory)
