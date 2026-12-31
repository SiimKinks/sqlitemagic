# Unit tests

Tests of queries, writes and repositories run on the computer against a real SQLite database. They need no device,
emulator or fake `Application`.

## Contents

- [Write a test](#write-a-test)
- [Run tests in parallel](#run-tests-in-parallel)
- [What such a test covers](#what-such-a-test-covers)
- [Library modules](#library-modules)
- [Shared and desktop modules](#shared-and-desktop-modules)

## Write a test

The plugin adds `sqlitemagic-testing` to the unit tests. Add a SQLite that runs on the computer and a test framework:

```kotlin
dependencies {
  testImplementation("androidx.sqlite:sqlite-bundled-jvm:<version>")
}
```

Version 2.7 supports Windows x64, Linux x64 and arm64, and Apple silicon Macs; 2.6.2 also supports Intel Macs. It does
not have to match the app's `androidx.sqlite` version. Migration tests use the same dependency.

`SqliteMagic.testBuilder()` returns the usual builder on a new, empty database in a temporary directory:

```kotlin
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.SqliteMagicDatabase
import com.siimkinks.sqlitemagic.testBuilder

class BookTest {
  @Before
  fun openDatabase() = SqliteMagic
    .testBuilder()
    .database(SqliteMagicDatabase())
    .driver(BundledSQLiteDriver())
    .openDefaultConnection()

  @Test
  fun `books are found by their author`() {
    val author = Author(name = "Frank Herbert")
    val book = Book(
      title = "Dune",
      pages = 412,
      author = author
    )
    book.insert()
      .execute()

    // Both tables start empty and generate their first ID independently.
    val expected = book.copy(
      id = 1,
      author = author.copy(id = 1)
    )
    val actual = Book.byAuthor(1)
      .queryDeep()
      .execute()
    assertEquals(listOf(expected), actual)
  }
}
```

- Open the database before each test: every `testBuilder()` has its own, so tests need no clean-up. Opening a small
  database takes milliseconds. `openDefaultConnection()` closes the previous default connection.
- Code that takes a `DbConnection` gets one from `openNewConnection()`.
- To test closing and reopening, open the same builder twice: it keeps its database, unless the `@Database` has no
  name and is therefore in memory.
- Register the app's triggers and connection settings on the test's builder as well. A function that adds them to a
  `SqliteMagic.DatabaseSetupBuilder` can serve the app and the tests.
- With `configureAutomatically = false`, add `com.siimkinks.sqlitemagic:sqlitemagic-testing` to the tests yourself.
- `SqliteMagic.setLoggingEnabled(true)` logs the SQL, time and changes of a test
  ([setup.md](setup.md#logging-and-downgrades)), in an Android module to the test's output.

## Run tests in parallel

Gradle can run test classes in several processes. Each has its own databases and its own default connection, so the
tests need no changes:

```kotlin
tasks.withType<Test>().configureEach {
  maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
}
```

Prefer this for code that uses the default connection, such as a repository that takes no connection.

Tests that run at the same time in one process, as with JUnit 5's parallel execution, share the default connection:
one test's `openDefaultConnection()` closes the database of another. Lock it in every test class that uses it. These
tests then take turns, while all other tests still run in parallel:

```kotlin
@ResourceLock("SqliteMagic default connection")
class BookRepositoryTest
```

Tests of code that takes a `DbConnection` need no lock. Give each its own connection, and use it for every statement
and transaction:

```kotlin
@Test
fun `authors use the test connection`() = SqliteMagic
  .testBuilder()
  .database(SqliteMagicDatabase())
  .driver(BundledSQLiteDriver())
  .openNewConnection()
  .use { connection ->
    val author = Author(name = "Frank Herbert")
    author.insert()
      .usingConnection(connection)
      .execute()

    val authors = (SELECT FROM AUTHOR)
      .usingConnection(connection)
      .execute()
    assertEquals(listOf(author.copy(id = 1)), authors)
  }
```

## What such a test covers

- SQLite's own errors, with their messages: catch or assert `android.database.SQLException`. `sqlitemagic-testing`
  brings a working copy of that class, because the one in the `android.jar` of unit tests drops the message.
- Everything SQLite does with the bundled driver. An app that ships `FrameworkSQLiteDriver` runs on the device's
  SQLite, which can be older and differs in errors, text and collations
  ([setup.md](setup.md#choose-a-driver)); keep instrumented tests for SQL that depends on them.
- Not upgrades: the database is always new. Use [migration tests](migrations.md#testing-migrations).
- Other Android classes are still the stubs of the `android.jar`: a tested class that calls `android.util.Log` needs
  `testOptions { unitTests.isReturnDefaultValues = true }`.

## Library modules

A library module with a `@SubmoduleDatabase` has no database of its own, so its tests declare one:

```kotlin
// build.gradle.kts
dependencies {
  kspTest("com.siimkinks.sqlitemagic:sqlitemagic-compiler:<sqlitemagic version>")
  testCompileOnly("com.siimkinks.sqlitemagic:sqlitemagic-annotations:<sqlitemagic version>")
}

// src/test
@Database(
  name = "feature-test.db",
  submodules = [FeatureDatabase::class]
)
object FeatureTestDatabase
```

`SqliteMagicDatabase()` in the tests is then the database of that module's tables. For instrumented tests use
`kspAndroidTest` and `androidTestCompileOnly`.

## Shared and desktop modules

`testBuilder()` works in `commonTest`, so a test runs on every target of the module, against `BundledSQLiteDriver` when
`commonMain` depends on `androidx.sqlite:sqlite-bundled`. Android's tests on the computer are off by default and need
the JVM's SQLite:

```kotlin
kotlin {
  android {
    withHostTest {}
  }
  sourceSets {
    getByName("androidHostTest").dependencies {
      implementation("androidx.sqlite:sqlite-bundled-jvm:<version>")
    }
  }
}
```

In `commonTest`, assert `androidx.sqlite.SQLiteException`. In a `kotlin("jvm")` module, tests go to `src/test` as in an
Android module.
