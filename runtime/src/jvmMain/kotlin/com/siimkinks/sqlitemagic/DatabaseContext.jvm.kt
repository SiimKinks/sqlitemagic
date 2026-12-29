package com.siimkinks.sqlitemagic

import android.app.Application
import com.siimkinks.sqlitemagic.migration.MigrationResources
import com.siimkinks.sqlitemagic.migration.asScripts

actual typealias DatabaseContext = Application

internal actual fun DatabaseContext.databasePath(name: String): String = getDatabasePath(name).path

internal actual fun DatabaseContext.migrationScripts() = MigrationResources { assets.open(it.name) }.asScripts()
