# Schema changes and migrations

The schema comes from the models; the build generates the migrations. The developer's job is to review what a release
migration does to existing data and to test it.

## Contents

- [How it works](#how-it-works)
- [Changing models safely](#changing-models-safely)
- [Releasing a database version](#releasing-a-database-version)
- [Editing migration scripts](#editing-migration-scripts)
- [Testing migrations](#testing-migrations)
- [Shared and desktop modules](#shared-and-desktop-modules)
- [Version control](#version-control)

## How it works

- **Debug builds** (`migrateDebugDatabase = true`, the default) record the current schema in `db/debug/<variant>` and
  generate a debug migration script next to it whenever the models change. The scripts are compiled into the app. The
  module with `@Database` writes one script that also covers its submodules. Each flavor has its own debug history,
  which building that flavor updates.
- Debug migrations are best effort: when one cannot be generated, the build warns and continues, and the next launch
  may recreate the debug database without its data.
- Debug versions are counted in each checkout, so debug migrations work only between builds from the same checkout.
  Clear the app's data when switching to a debug build from another machine or from CI.
- **Release builds** run only the scripts of published releases. Raising `@Database(version)` without publishing a
  release runs no script: the new schema reaches fresh installs only, and upgraded installs break.
- On open, the library runs, for every version between the installed and the current one, each submodule's
  `<submodule><version>.sql` and then `<version>.sql`, inside the upgrade's transaction. A failing line rolls
  the whole upgrade back and names the script and line.
- Persistent views are dropped and recreated on every upgrade, and debug builds recreate a view whose query changed on
  the next open. Temporary tables and views are created on every open.

## Changing models safely

| Change | What the generated migration does | Do instead, when data must survive |
| --- | --- | --- |
| Add a nullable property | `ALTER TABLE … ADD COLUMN` (a rebuild when not added last) | nothing |
| Add a non-null property | `ALTER TABLE … ADD COLUMN` (a rebuild when not added last); existing rows get the SQL default (`@Column(defaultValue)` or the storage type's implicit default, such as `''` or `0`), never the Kotlin default | set `defaultValue` to match the Kotlin default; a transformed type needs one its decoder accepts |
| Add a non-null relationship, `@ForeignKey`, `@Unique` or unique-index column | rebuilds the table empty, without copying its rows | add it nullable, or fill it in the script |
| Make a nullable property non-null | rebuilds the table, NULLs become the SQL default; rows that cannot take a default are deleted | give it `@Column(defaultValue)` (one its decoder accepts for a transformed type), or update the NULLs in the script first |
| Rename a property | drops the old column, adds the new one; an integer `@Id` keeps its values, unless the table is `WITHOUT_ROWID` | keep the column with `@Column("old_name")` |
| Change a property's stored type or its transformer's encoding | a new stored type rebuilds the table and copies the old values as they are (a name in an INTEGER column reads as `0`); a new encoding of the same type generates nothing | convert every stored value in the script: `UPDATE book SET status = CASE status WHEN 'DRAFT' THEN 0 WHEN 'PUBLISHED' THEN 1 END` |
| Rename a class | renames the table when its columns are unchanged; otherwise drop plus create | keep the name with `@Table("old_name")` |
| Remove a property or class | drops the column (rebuild) or table | confirm the data is no longer needed |
| Change a view query | recreates the view | nothing |
| Add or change `@ForeignKey` | a new nullable property is added with `ALTER TABLE … ADD COLUMN`; otherwise rebuilds the table. References to missing rows are set to NULL where a column is nullable; other such rows, and all with `onDelete = CASCADE`, are deleted | fix dangling rows in the script first |
| Remove `@ForeignKey` | rebuilds the table without the foreign key and keeps its rows, even when the migration deletes the rows they reference | nothing |
| Add, change or remove a full-text index | drops a removed or changed index before the table statements. Creates an added or changed one after them and refills it from every row of the table, including rows the script added: FTS5 with `INSERT INTO "<index>"("<index>") VALUES ('rebuild')`, FTS4 with `INSERT INTO "<index>"(docid, …) SELECT … FROM "<table>"`. A rebuild or rename of its table replaces the index the same way; added columns leave it alone | nothing; the refill runs at the upgrade |
| Add or remove `@RowId` | rebuilds the table, copying each row's row ID between the rowid and the `@RowId` column, so row IDs and child rows survive; a former `WITHOUT_ROWID` table gets new row IDs, and an existing column that gains `@RowId` keeps its own values | an existing column's values are unique |

Every step that discards data is printed as a build warning (`Migration deletes …`, dropped columns and tables), in
debug builds and by the release tasks. So is a step that fills existing rows of a transformed
column with its implicit default (`Migration fills existing rows …`), which its decoder may reject on every read.
Refilling the full-text index of an existing table (`Migration rebuilds full-text index …`) is printed too, because
it reads the whole table while the upgrade opens the database. When the new index replaces one, under the same name or
another, the warning adds that the replaced index's settings set through raw SQL, such as `'automerge'` or FTS5's
`'rank'`, are lost; re-apply them at the end of the script. Treat each warning as a decision to settle, not noise.

## Releasing a database version

1. Preview: `./gradlew preview<Variant>DbMigration` (for example `previewReleaseDbMigration`) prints the schema
   changes since the last release, the warnings and the SQL, and saves them in
   `build/sqlitemagic/<variant>/migration-preview`. It publishes nothing and needs no version change.
2. Resolve the warnings in the models where possible (nullable, defaults, `@Column("old_name")`), and preview again.
3. Raise `@Database(version)` by one and run `./gradlew migrate<Variant>Db`. It records the release schema in
   `db/releases` and writes `src/<build type>/assets/<version>.sql` (`src/release/assets`, for every flavor).
4. Review the script; add data fixes ([below](#editing-migration-scripts)).
5. Run the migration tests; commit `db/releases` and the script with the model change.
6. Build the release in a separate Gradle run; a run that also writes the script does not package it.

Keep the version as a single constant (for example a `buildConfigField`) when several places need it.

All product flavors share one release history in `db/releases` and one script per version in
`src/<build type>/assets`: keep `@Table` models identical across flavors (declare a flavor-only table in the shared
models and leave it unused elsewhere), and run `migrate<Variant>Db` for the selected migration release variant: the
first release variant, or the one set with `sqlitemagic { migrationTesting { releaseVariant = "paidRelease" } }`.
Other variants' release tasks fail while migration testing is on (the default in application modules).

## Editing migration scripts

- A script is one SQL statement per line; blank lines and `--` comments are allowed. A `CREATE TRIGGER` line holds
  the whole trigger, its `BEGIN … END` body included.
- The upgrade's transaction wraps every script: lines with `BEGIN`, `COMMIT`, `END` or `ROLLBACK` fail it, while
  `SAVEPOINT`, `RELEASE` and `ROLLBACK TO` work.
- Put data fixes where they apply: `UPDATE … SET column = … WHERE column IS NULL` before the rebuild statements that
  would delete or default those rows, backfills after the column exists. Debug migrations do not include these fixes:
  clear the debug app's data.
- A release that changes only data gets no generated script: after raising the version, create `<version>.sql` where
  the generated one would be, then run `migrate<Variant>Db`, which keeps and records it.
- Declare triggers with `TRIGGER` and register them on the builder ([triggers.md](triggers.md)), not in scripts. They
  need no migration and do not run while scripts do. The builder must keep registering them.
- Models cannot declare virtual tables other than full-text indexes, and release scripts run only on upgrades, never on
  a fresh install, where the schema comes from the models alone. The library has no supported place for them.
- Edit only release scripts that have not shipped. A shipped script is history; fix forward in the next version.
- Do not edit `db/` files or debug scripts; they are regenerated.

## Testing migrations

Application modules get JVM migration test support. Add a JVM driver and a test framework to unit tests
(`testImplementation("androidx.sqlite:sqlite-bundled-jvm:<version>")`), then:

```kotlin
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.siimkinks.sqlitemagic.MigrationTestResult
import com.siimkinks.sqlitemagic.SqliteMagicMigrationDatabase
import com.siimkinks.sqlitemagic.SqliteMagicMigrationTestHelper

class DatabaseMigrationTest {
  private val migrations = SqliteMagicMigrationTestHelper(
    descriptor = SqliteMagicMigrationDatabase,
    driver = BundledSQLiteDriver()
  )

  @Test
  fun `all releases migrate to the current schema`() {
    migrations.use(SqliteMagicMigrationTestHelper::validateAllMigrations)
  }

  @Test
  fun `books from version 4 get zero pages`() {
    migrations.use { helper ->
      helper
        .createDatabase(
          name = "library",
          version = 4
        )
        .use { database ->
          database.execute(
            sql = "INSERT INTO author(id, name) VALUES (?, ?)",
            bindArgs = listOf(7L, "Frank Herbert")
          )
          database.execute(
            sql = "INSERT INTO book(id, title, author) VALUES (?, ?, ?)",
            bindArgs = listOf(1L, "Dune", 7L)
          )
        }
      helper
        .runMigrationsAndValidate(
          name = "library",
          fromVersion = 4
        )
        .use { database ->
          assertEquals(
            MigrationTestResult(
              columns = listOf("id", "pages"),
              rows = listOf(listOf(1L, 0L))
            ),
            database.query("SELECT id, pages FROM book")
          )
        }
    }
  }
}
```

- `validateAllMigrations` checks that every recorded release migrates to exactly the current schema, full-text indexes
  and their triggers included. Keep it in every app with a released database.
- Every migration test also checks each full-text index against its table's rows (`integrity-check`, and for FTS4 a
  comparison of its copy of the text with the table), which only sees rows a test seeded; `validateAllMigrations`
  migrates empty databases.
- Data tests seed an old version with raw SQL and assert rows after `runMigrationsAndValidate`; write one for every
  migration that transforms or may delete data, and for every script edited to move rows into or out of a table with
  a full-text index.
- Also upgrade a real install on a device or emulator before shipping a migration that rebuilds tables.

## Shared and desktop modules

A shared (Kotlin Multiplatform) or `kotlin("jvm")` module has no variants and no assets, so its release scripts are
compiled into the app like the debug scripts. Everything above applies, with these names and places:

| | Android module | Shared or desktop module |
| --- | --- | --- |
| Release tasks | `preview<Variant>DbMigration`, `migrate<Variant>Db` | `previewDbMigration`, `migrateDb` |
| Release scripts | `src/<build type>/assets` | `db/migrations` |
| Debug scripts | `db/debug/<variant>` | `db/debug/shared` |
| Migration tests | unit tests of the application module | `jvmTest` with a `jvm()` target, `test` in a `kotlin("jvm")` module, or `androidHostTest`, enabled with `kotlin { android { withHostTest {} } }` |

- The app picks its history when it opens the database: a debuggable Android app or a debug iOS or macOS binary runs the
  debug migrations, any other the release migrations. There is nothing to configure, except on the desktop JVM:
  `SqliteMagic.builder(directory, debugMigrations = true)` runs the debug migrations. Use another directory for that
  database, because opening it with the release migrations deletes its data.
- The release tasks, the tests and all scripts belong to the module with `@Database`. When that is an Android app, the
  changes of its shared submodules are in the app's scripts.

To move the database of a released Android app into a shared module, keep the database name and version and:

1. Move the models and `@Database` to `commonMain`, and make the shared module depend on its submodules.
2. Move the application's `db/releases/*.struct` to the shared module's `db/releases`, and
   `src/<build type>/assets/*.sql` to its `db/migrations`. Delete `db/releases/manifest.json`.
3. Run `./gradlew :shared:generateSqliteMagicMigrationManifest`, then the migration tests.

Released installs keep upgrading from every version. Debug installs begin a new debug history, so their data is
deleted on the next launch. With `migrateDebugDatabase = false`, uninstall the debug app first: a debug build of an
Android module always has database version 1.

## Version control

Commit `db/releases/` and the release scripts (`src/<release build type>/assets/*.sql`, or `db/migrations/*.sql` in a
shared module). Ignore the regenerated debug history:

```gitignore
**/db/debug/
```

To clear the regenerated state, run `./gradlew cleanSqliteMagicMetadata`; with a project path, such as
`:app:cleanSqliteMagicMetadata`, it cleans only that module. It empties `db/` except `releases` and `migrations`.

Version 3.1.0 and earlier kept this state in `db/latest*` and `src/debug/assets/*.sql`. The first debug build continues
from it, so debug databases keep their data. Delete those files once every debug install has been updated, or right
away if you run `cleanSqliteMagicMetadata`: its new history reuses the old version numbers.
