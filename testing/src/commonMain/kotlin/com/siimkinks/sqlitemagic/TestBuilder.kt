package com.siimkinks.sqlitemagic

import androidx.annotation.CheckResult
import com.siimkinks.sqlitemagic.SqliteMagic.DatabaseSetupBuilder

/**
 * Create a new database connection configuration builder for a unit test.
 *
 * The database starts empty, in a new temporary directory. Opening more connections with the same builder opens the
 * same database again, unless it has no name and is therefore in memory.
 *
 * Unit tests of Android modules run on the computer, so they need a driver that works there, such as
 * `BundledSQLiteDriver` with the `androidx.sqlite:sqlite-bundled-jvm` artifact.
 *
 * Example:
 * ```
 * @BeforeTest
 * fun openDatabase() = SqliteMagic
 *     .testBuilder()
 *     .database(SqliteMagicDatabase())
 *     .driver(BundledSQLiteDriver())
 *     .openDefaultConnection()
 * ```
 *
 * @return A new database connection configuration builder
 */
@CheckResult
expect fun SqliteMagic.testBuilder(): DatabaseSetupBuilder
