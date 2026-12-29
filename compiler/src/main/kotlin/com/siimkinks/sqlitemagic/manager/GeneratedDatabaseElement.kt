package com.siimkinks.sqlitemagic.manager

import com.siimkinks.sqlitemagic.Environment
import com.siimkinks.sqlitemagic.dbconfig.DatabaseMetadata
import com.siimkinks.sqlitemagic.dbconfig.SubmoduleDatabaseMetadata
import com.siimkinks.sqlitemagic.index.IndexElement
import com.siimkinks.sqlitemagic.model.TableElement
import com.siimkinks.sqlitemagic.view.ViewElement
import com.squareup.kotlinpoet.ClassName

internal data class GeneratedDatabaseElement(
  val className: ClassName,
  val submoduleName: String?,
  val databaseMetadata: DatabaseMetadata,
  val isDebug: Boolean,
  val tables: List<TableElement>,
  val views: List<ViewElement>,
  val indices: List<IndexElement>,
  val submodules: List<SubmoduleDatabaseMetadata>,
  val isShared: Boolean = false,
  val debugVersion: Int? = null
) {
  val isSubmodule get() = submoduleName != null
  val shouldGenerate get() = tables.isNotEmpty() || views.isNotEmpty() || submodules.isNotEmpty()
  val databaseVersion get() = databaseMetadata.dbVersion ?: 1

  fun withDebugVersion(version: Int?) = when {
    isShared -> copy(debugVersion = version)
    else -> copy(
      databaseMetadata = databaseMetadata.copy(
        dbVersion = version ?: databaseMetadata.dbVersion
      )
    )
  }
}

internal fun Environment.generatedDatabaseElement() = GeneratedDatabaseElement(
  className = getGenClassesManagerClassName(),
  submoduleName = submoduleName,
  databaseMetadata = dbMetadata,
  isDebug = options.isDebugVariant,
  tables = tableElements.values.sortedBy(TableElement::declarationOrder),
  views = viewElements.values.sortedBy(ViewElement::declarationOrder),
  indices = indexElements.values.toList(),
  submodules = submoduleDatabases.orEmpty(),
  isShared = options.isShared
)
