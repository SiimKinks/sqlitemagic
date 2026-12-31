# Kotlin Multiplatform and desktop

Start with [setup](setup.md) for plugin options, drivers and connection settings.

## Contents

- [Shared and desktop modules](#shared-and-desktop-modules)
- [Swift](#swift)
- [App groups and the background on iOS](#app-groups-and-the-background-on-ios)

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
same [setup as an Android module](setup.md#dependencies) without variants. If an Android app uses its models, the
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
  is a [downgrade](setup.md#logging-and-downgrades), which deletes its data.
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
