# Setup

Dependencies, the SQLite driver, initialization, connection tuning, modules and logging.

## Contents

- [Dependencies](#dependencies)
- [Plugin options](#plugin-options)
- [Initialize](#initialize)
- [Choose a driver](#choose-a-driver)
- [Connections and their defaults](#connections-and-their-defaults)
- [Models in several modules](#models-in-several-modules)
- [Shared and desktop modules](#shared-and-desktop-modules)
- [Logging and downgrades](#logging-and-downgrades)

## Dependencies

SqliteMagic 3 supports Android API 24 and newer, iOS, macOS and desktop apps on Java 11 and newer, with Kotlin and KSP.
Its artifacts are built with Kotlin 2.4, so the module needs a Kotlin compiler that reads its metadata: Kotlin 2.3 or
newer. The build needs Java 21, Gradle 9.1 and KSP 2.3.14, or newer; older KSP versions sometimes fail to resolve
classes when several modules build in parallel. Apply the KSP plugin next to the SqliteMagic plugin; the plugin adds the
runtime, annotations and KSP processor. Every `com.siimkinks.sqlitemagic:*` artifact uses the plugin's version.

```kotlin
plugins {
  id("com.android.application")
  id("com.google.devtools.ksp")
  id("com.siimkinks.sqlitemagic")
}

dependencies {
  // one driver, in the module that builds the SqliteMagic setup
  implementation("com.siimkinks.sqlitemagic:sqlitemagic-framework-driver:<sqlitemagic version>") // device SQLite
  // or: implementation("androidx.sqlite:sqlite-bundled:<androidx.sqlite version>")               // bundled SQLite

  // the reactive adapter the module uses, if any
  implementation("com.siimkinks.sqlitemagic:sqlitemagic-coroutines:<sqlitemagic version>")
  // implementation("com.siimkinks.sqlitemagic:sqlitemagic-rxjava3:<sqlitemagic version>")
  // implementation("com.siimkinks.sqlitemagic:sqlitemagic-rxjava2:<sqlitemagic version>")
}
```

- The adapters do not bring kotlinx-coroutines or RxJava: a module that uses their types declares them itself.
- Library modules that only hold models need no driver: the runtime brings `androidx.sqlite` for the generated code.
- SqliteMagic 3 is published from source to Maven local or a self-hosted repository (see the README); keep
  `mavenLocal()` or that repository in both `pluginManagement` and `dependencyResolutionManagement`.

## Plugin options

All optional; these are the defaults:

```kotlin
sqlitemagic {
  configureAutomatically = true          // add runtime, annotations and processor dependencies
  publicKotlinExtensionFunctions = false // generated insert()/update()/… are internal unless this is true
  migrateDebugDatabase = true            // debug builds migrate automatically when the schema changes
  migrationTesting {
    enabled = true                       // generate JVM migration test support, except in submodules
    releaseVariant = null                // Android app modules: release variant whose history tests validate;
                                         // null = first release variant
  }
}
```

Set `publicKotlinExtensionFunctions = true` in a module whose models other modules write: the generated entity
operations are `internal` by default.

## Initialize

Annotate one class with `@Database` (usually the `Application`), build the generated `SqliteMagicDatabase` into the
default connection once in `Application.onCreate`, and keep it for the process lifetime:

```kotlin
import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.SqliteMagicDatabase
import com.siimkinks.sqlitemagic.annotation.Database
import com.siimkinks.sqlitemagic.framework.FrameworkSQLiteDriver

@Database(
  name = "library.db",
  version = 1
)
class App : Application() {
  override fun onCreate() {
    super.onCreate()
    SqliteMagic.builder(this)
      .database(SqliteMagicDatabase())
      .driver(FrameworkSQLiteDriver())
      .openDefaultConnection()
  }
}
```

- `openDefaultConnection()` only configures; the database opens on first use, creating or migrating the schema then.
  There is no other hidden startup cost, and nothing to close.
- Every query, statement and entity operation uses the default connection unless given another with
  `usingConnection(connection)`. Do not close or replace the default connection during normal operation.
- `openNewConnection()` on the same builder returns a separate `DbConnection`, for example to a second database
  file with `.name("cache.db")`; close it when done. Pass it explicitly with `usingConnection(…)`.
- A reactive adapter adds builder options: `dispatchCoroutineQueriesOn(dispatcher)` (coroutines, default
  `Dispatchers.IO`), `scheduleRxQueriesOn(scheduler)` (RxJava, default `Schedulers.io()`). Import them from the
  adapter's package.

## Choose a driver

There is no default driver. Keep the project's choice; for a new project:

| | `FrameworkSQLiteDriver` (`sqlitemagic-framework-driver`) | `BundledSQLiteDriver` (`androidx.sqlite:sqlite-bundled`) |
| --- | --- | --- |
| SQLite version | the device's: 3.9 on API 24, 3.28 on API 30, 3.39 on API 34 | recent, the same on every device |
| APK size | nothing added | about 1.3 MB per ABI |
| Errors | Android's typed `SQLiteException` subclasses | plain `SQLException`, result code in the message |
| Text | ICU case folding in `LOWER`/`UPPER`/`LIKE`, `LOCALIZED` and `UNICODE` collations | ASCII-only folding, no Android collations |
| Tooling | Android Studio Database Inspector | none |
| Limits | a row larger than a cursor window (~2 MB) cannot be read; `RETURNING` re-runs per window | none of these |
| Full-text search | FTS4 only, with the `icu` tokenizer | FTS5 and FTS4, no `icu` tokenizer |

- Choose bundled when the app needs newer SQL on every supported device: window functions (SQLite 3.25), `FILTER`
  (3.30), `RIGHT`/`FULL` joins (3.39), row values (3.15) or `RETURNING` (3.35). On the framework driver those fail on
  older devices when the statement is prepared; the library does not check versions or fall back.
- Choose bundled also for FTS5 full-text search with its ranking and highlighting
  ([full-text-search.md](full-text-search.md)): the framework driver has no FTS5 module on any API level, so a schema
  with an FTS5 index fails to open there. FTS4 indexes work on both.
- Choose framework when locale-aware text handling, minimal APK size or the Database Inspector matter.
- On the framework driver, each connection takes the app's default locale when it opens. After the locale changes
  while the app runs, connections that open later sort `LOCALIZED` text by the new locale and the earlier ones by the
  old locale until the app restarts.
- On the framework driver, each process's first open of a WAL database logs
  `E/SQLiteLog: (5) statement aborts … [PRAGMA journal_mode=…]` and
  `W/SQLiteConnection: Could not change the database journal mode …`. The driver keeps the file in WAL on purpose;
  they need no fix.
- Switching an installed app from framework to bundled is safe for the file; once the schema uses SQL the device's
  SQLite lacks, only a SQLite that has it can open the file.
- With the bundled driver, never open the same file through Android's database APIs (`SQLiteDatabase`,
  `SQLiteOpenHelper`, other libraries): two SQLite libraries in one process do not see each other's locks and can
  corrupt it.

## Connections and their defaults

File databases run in WAL mode with one writer connection and up to four reader connections that open on demand:

- Reads run alongside writes and see the last committed data; the thread that runs a transaction reads its own
  changes. Reads of temporary tables and views, and raw SELECTs that declare no tables, run on the writer.
- A statement waits up to `connectionPoolTimeout` (30 s) for a connection other threads hold, then throws
  `SQLException`. A long transaction blocks every other writer for its duration: keep transactions short.
- `PRAGMA busy_timeout = 3000` for locks held by other connections or processes.
- `PRAGMA synchronous = NORMAL`, set together with WAL: a commit just before power loss can roll back, the file
  stays intact.
- `PRAGMA wal_autocheckpoint = 1000`, SQLite's default, also set together with WAL (the framework would set 100): a
  commit checkpoints the WAL into the database once it holds about 4 MB.
- Foreign keys are enforced (`PRAGMA foreign_keys = ON`) when any model declares a `@ForeignKey`. Every database
  upgrade enforces them, whatever the models or `configureConnection` say, and
  restores the setting afterwards.
- `PRAGMA recursive_triggers = ON` when any table has a full-text index, so replaced rows leave the index
  ([full-text-search.md](full-text-search.md)). It is also on when [triggers](triggers.md) are registered, and
  `configureConnection` can then turn it off.
- The database is a set of files: `<name>`, `<name>-wal`, `<name>-shm`. Backups and copies must include all three, or
  run `PRAGMA wal_checkpoint(TRUNCATE)` first.
- A corrupt database fails with an exception and its files are kept.

Tune them on the builder; `configureConnection` runs on every connection after the defaults:

```kotlin
import androidx.sqlite.execSQL

SqliteMagic.builder(this)
  .database(SqliteMagicDatabase())
  .driver(BundledSQLiteDriver())
  .readerConnections(2)                 // 0: one connection, no WAL defaults; left to configureConnection
  .connectionPoolTimeout(10.seconds)    // Duration.INFINITE waits without limit
  .configureConnection { connection ->
    connection.execSQL("PRAGMA synchronous = FULL")
  }
  .openDefaultConnection()
```

`DbConnection.clearData()` deletes all rows of all tables, for example on sign-out. It clears children before
their parents along cascade relationships where possible. Observers are notified.

## Models in several modules

- A library module with models applies the same plugins, declares `@SubmoduleDatabase("name")` on one class, and
  usually sets `publicKotlinExtensionFunctions = true`.
- The application's `@Database` lists them:
  `@Database(name = …, version = …, submodules = [FeatureDatabase::class])`.
- The application needs each listed module as a dependency, directly or through the `api` of another module. Flavors and
  build types match as for any other dependency, including `matchingFallbacks` and `missingDimensionStrategy`.
- To test a library module on its own, declare a `@Database(submodules = [FeatureDatabase::class])` in its
  `androidTest` sources and add the processor and annotations there:
  `kspAndroidTest("com.siimkinks.sqlitemagic:sqlitemagic-compiler:<sqlitemagic version>")` and
  `androidTestCompileOnly("com.siimkinks.sqlitemagic:sqlitemagic-annotations:<sqlitemagic version>")`.
- Transformers declared in another module are registered with `externalTransformers = [ThatObject::class]` on
  `@Database` or `@SubmoduleDatabase`, naming the class or object that holds the functions.
- Generated tables, columns and `SqlType` selectors live in `com.siimkinks.sqlitemagic` in every module.

## Shared and desktop modules

A Kotlin Multiplatform module can hold the models, the queries and the database of Android, iOS, macOS and desktop JVM
apps. Apply the SqliteMagic and KSP plugins to it; the plugin adds the runtime, annotations and KSP processor to
`commonMain`:

```kotlin
plugins {
  kotlin("multiplatform")
  id("com.android.kotlin.multiplatform.library")
  id("com.google.devtools.ksp")
  id("com.siimkinks.sqlitemagic")
}

kotlin {
  android {
    namespace = "com.example.shared"
    compileSdk = 37
    minSdk = 24
  }
  iosArm64()
  iosSimulatorArm64()
  macosArm64() // a native macOS app
  jvm()        // a desktop app on Windows, Linux or macOS

  sourceSets {
    commonMain.dependencies {
      implementation("androidx.sqlite:sqlite-bundled:<androidx.sqlite version>")
      implementation("com.siimkinks.sqlitemagic:sqlitemagic-coroutines:<sqlitemagic version>") // if used
    }
  }
}
```

Only creating the builder differs by platform, so pass it to shared code:

```kotlin
// commonMain
@Database(
  name = "library.db",
  version = 1
)
object LibraryDatabase

fun openDatabase(builder: SqliteMagic.DatabaseSetupBuilder) = builder
  .database(SqliteMagicDatabase())
  .driver(BundledSQLiteDriver())
  .openDefaultConnection()

// androidMain, called when the Android app starts
fun openDatabase(application: Application) = openDatabase(SqliteMagic.builder(application))

// iosMain, called when the iOS app starts
fun openDatabase() = openDatabase(SqliteMagic.builder())

// macosMain
fun openDatabase() = openDatabase(SqliteMagic.builder("${NSHomeDirectory()}/Library/Application Support/Library"))

// jvmMain; the desktop app decides whether it runs the debug or the release migrations
fun openDatabase(directory: File, isDevelopment: Boolean) = openDatabase(
  SqliteMagic.builder(
    directory = directory,
    debugMigrations = isDevelopment
  )
)
```

Declare the targets the app has. A multiplatform module needs `jvm()`, or an Android target next to its iOS or macOS
targets, so add `jvm()` when it has only an Android target or only iOS and macOS targets.

A module for the desktop alone can also be a plain `kotlin("jvm")` module, with its code in `src/main/kotlin` and the
same setup as the Android module above but without variants. An Android app can use its models as well, but then the
module must not catch `androidx.sqlite.SQLiteException`: Android does not have that class, so the catch never matches.
Catch the exception in the apps, or use a multiplatform module with both targets.

- An app that uses the SqliteMagic API itself, such as for queries outside the shared module, also depends on
  `com.siimkinks.sqlitemagic:sqlitemagic`.
- In a multiplatform module, models, `@Database` and transformers go to `commonMain`; the plugin processes no other
  source set. Its code is generated into `commonMain`, so shared queries use it like in an Android module.
- `SqliteMagic.builder()` on iOS keeps the database in Application Support; pass a directory to keep it elsewhere,
  such as in an app group. macOS and the desktop JVM have no default directory. The builder creates a missing one.
- A desktop JVM app cannot tell whether it is a debug build, so it passes `debugMigrations = true` while it is
  developed, for example from a system property that only the `run` task sets. On macOS, a debug binary runs the debug
  migrations. In both, use another directory during development: opening a debug database with the release migrations
  is a [downgrade](#logging-and-downgrades), which deletes its data.
- Drivers: `BundledSQLiteDriver` works on every platform, `NativeSQLiteDriver` (`androidx.sqlite:sqlite-framework`)
  uses the SQLite of iOS and macOS. Use one of them: in an app with both libraries, both drivers run on the bundled
  SQLite. `FrameworkSQLiteDriver` is for Android only, the RxJava adapters are for Android and the desktop JVM.
- On the desktop JVM, `androidx.sqlite:sqlite-bundled` 2.7 supports Windows x64, Linux x64 and arm64, and Apple silicon
  Macs. Version 2.6.2 also supports Intel Macs.
- `NativeSQLiteDriver` must be linked with `-lsqlite3`: add `binaries.configureEach { linkerOpts("-lsqlite3") }` to
  every iOS and macOS target, for dynamic frameworks and Kotlin test binaries. With a static framework
  (`isStatic = true`) also add `-lsqlite3` to Other Linker Flags of the app.
- A blocking `execute()` in a coroutine `withTransaction { … }` belongs to the transaction only while the block stays
  on the transaction's dispatcher on iOS and macOS. After `withContext(…)` it times out or misses the transaction's
  changes; use `await()` and `runQueryOnce()` there, which work on every platform.
- A shared or desktop module can also be a submodule (`@SubmoduleDatabase`) of another one or of an Android application
  module. An Android library module cannot be a submodule of a shared or desktop module.
- Migrations live in the shared module and work differently there:
  [migrations.md](migrations.md#shared-and-desktop-modules).
- Android's classes are not available in `commonMain`. Catch `androidx.sqlite.SQLiteException`, which is
  `android.database.SQLException` on Android, and import `CONFLICT_IGNORE` and the other algorithms from
  `com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion`.

### Swift

A Swift app calls the shared module's own functions, which use SqliteMagic inside. A Kotlin exception that reaches
Swift ends the app unless the function declares it, so declare it on every function that uses the database:

```kotlin
// commonMain: try await book.rename(title: "Dune") in Swift
@Throws(Exception::class)
suspend fun Book.rename(title: String) = (
  UPDATE
      TABLE BOOK
      SET (BOOK.TITLE to title)
      WHERE (BOOK.ID IS checkNotNull(id))
)
.await()

// iosMain: Swift cannot collect a Flow
class Observation internal constructor(private val job: Job) {
  fun cancel() = job.cancel()
}

fun observeBooks(onChange: (List<Book>) -> Unit) = Observation(
  (SELECT FROM BOOK)
    .observe()
    .runQuery()
    .onEach(onChange)
    .launchIn(CoroutineScope(Dispatchers.Main))
)
```

The [sample](https://github.com/SiimKinks/sqlitemagic/tree/3.x/sqlitemagic-sample) has a SwiftUI and a Compose app on
one shared module.

### App groups and the background on iOS

- To share a database with a widget or another extension, pass the app group's directory to
  `SqliteMagic.builder(directory)` in both. `observe()` sees only the writes of its own process: read again when the
  app becomes active, and reload the widget's timeline after a write.
- iOS ends an app that is suspended while it holds a lock on a file in an app group (`0xdead10cc`). Run writes that can
  outlast the foreground, such as a sync, in a background task (`beginBackgroundTask` or `performExpiringActivity`).
  An idle open database does not cause this: iOS allows the lock that WAL mode keeps on an unencrypted database.
- After the device restarts, the database cannot be opened until the user unlocks it once. Code that iOS starts in the
  background, such as for a notification, must handle that failure.

### Tests

Migration tests run on the computer ([migrations.md](migrations.md#shared-and-desktop-modules)). Tests of
queries in `commonTest` can use a real database on every platform, with the builder from an `expect` function:

```kotlin
// androidHostTest, with withHostTest { isReturnDefaultValues = true } and androidx.sqlite:sqlite-bundled-jvm
actual fun databaseIn(directory: String) = SqliteMagic.builder(
  object : Application() {
    override fun getDatabasePath(name: String) = File(directory, name)

    override fun getApplicationInfo() = ApplicationInfo()
  }
)

// jvmTest, with androidx.sqlite:sqlite-bundled-jvm
actual fun databaseIn(directory: String) = SqliteMagic.builder(File(directory))

// appleTest
actual fun databaseIn(directory: String) = SqliteMagic.builder(directory)
```

## Logging and downgrades

- `SqliteMagic.setLoggingEnabled(BuildConfig.DEBUG)` logs database actions, on the desktop JVM with
  `System.getLogger("SqliteMagic")`; `SqliteMagic.setLogger(logger)` routes them (`Logger.logDebug`,
  `Logger.logError`). Every failing entity operation logs one `Operation failed` error; query and statement errors are
  only thrown. Query times are not logged; time them in the caller.
- When the installed database version is higher than the app's (a downgrade), the default downgrader drops and
  recreates every table and view, deleting all data. Provide `downgrader { connection, oldVersion, newVersion -> … }`
  (a `DbDowngrader`) to do something else; it runs in an exclusive transaction with a `SQLiteConnection`.
