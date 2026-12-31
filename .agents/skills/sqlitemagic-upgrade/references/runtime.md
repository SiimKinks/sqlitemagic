# Runtime and schema changes

Check writes, transactions, observation and installed data even when the code still compiles.
For query results and views see [query behavior](behavior.md).

## Contents

- [Entity operations throw SQLite's exceptions](#entity-operations-throw-sqlites-exceptions)
- [The schema follows Kotlin nullability](#the-schema-follows-kotlin-nullability)
- [Transactions](#transactions)
- [Observation](#observation)
- [Drivers and connections](#drivers-and-connections)
- [Values and SQL text](#values-and-sql-text)
- [Release and diagnostics](#release-and-diagnostics)

## Entity operations throw SQLite's exceptions

`insert()` and `persist()` wrapped SQLite errors in `OperationFailedException`, and a bulk insert or persist conflict
returned `false`. Now single and bulk insert, persist, update and delete throw the driver's exception as it is, roll
back bulk work, and `observe()` emits it. The exception is an `android.database.SQLException`: `FrameworkSQLiteDriver`
throws Android's typed subclasses such as `SQLiteConstraintException`, while `BundledSQLiteDriver` throws a plain
`SQLException` with SQLite's result code in the message.

- `OperationFailedException` remains only for outcomes SQLite completes without an error: an `update().observe()` that
  changed no row, an insert that wrote no row under a non-ignoring conflict algorithm, a skipped relationship write and
  a relationship that resolved to a NULL ID. `CONFLICT_IGNORE` results are unchanged.
- An entity `observe()` resolves the default connection when subscribed, not when `observe()` is called; a `Single`
  built before setup no longer throws at the call.
- Each failing terminal logs one `Operation failed` error; entity transactions no longer log
  `Error while executing db transaction`.
- Find: `catch (… OperationFailedException …)`, `onError` handlers matching it, and uses of a bulk insert/persist
  `Boolean` result.
- Do: catch `android.database.SQLException`, which every driver throws, and treat a bulk conflict as an exception,
  not `false`. Catching `SQLiteConstraintException` matches only on `FrameworkSQLiteDriver`.

## The schema follows Kotlin nullability

Legacy tables allowed NULL even for non-null Kotlin properties. Readers could return `0` or `false` or fail.
Now a non-null property requires a non-NULL stored value, even if its encoder returns a nullable type.
A relationship follows its own property's nullability. Fields inside a nullable embedded value remain nullable.

Review the SQL from `preview<Variant>DbMigration`. Each affected table is rebuilt once.

- Where a default exists, NULLs become the SQL default, such as `0`, `0.0`, `''`, an empty blob or a value from
  `@Column(defaultValue)`. Check that the decoder accepts the replacement and that it means
  the right thing. Check raw writers and `@ObjectToDbValue` functions for new NULLs that SQLite will reject.
- **Rows can disappear.** Where no default exists, the rebuild filters out rows with NULL and can delete
  their `ON DELETE CASCADE` dependents. Look for `INSERT INTO … SELECT … WHERE … IS NOT NULL` in the preview.
  Check required relationships, foreign keys, unique columns and unique indexes.
  Adding a required column without a default can empty the table.
- Resolve every `Migration deletes …` warning. Make the property nullable if NULL is valid, choose a valid
  default where allowed or repair the data in SQL before rebuilding. Follow the
  [release procedure](database-upgrade.md#release-the-upgrade).

## Transactions

- A failed, ignored or ineffective bulk or recursive write rolls back its own savepoint. An entity delete runs
  without one. Legacy could roll back the caller's whole transaction. If the caller must abort, propagate the
  failure or end a manual transaction without `markSuccessful()`.
- Bulk and recursive writes now run after `markSuccessful()` where they previously threw. Keep writes before
  that call and go straight to `end()` afterwards.
- After `CONFLICT_ROLLBACK` or `RAISE(ROLLBACK)` rolls back the transaction, further statements and nested
  transactions throw `IllegalStateException`. Legacy ran them outside the transaction. End it immediately.

## Observation

- Changes during an emission coalesce into one further emission, even for writes in the callback. Count rows
  or events in the database, never emissions.
- Observing a closed connection completes without emitting. A `Single` such as `runQueryOnceOrDefault()`,
  a `Single`-returning `runQueryOnce()` or a raw list query without declared tables fails with
  `NoSuchElementException`.
- A failed UPDATE or DELETE that reached SQLite still notifies observers. For raw UPDATE and DELETE, declare
  changed tables with `notifies(…)`. Foreign key actions and registered triggers extend that set.
- `count()` drops joins needed only to load entities. It observes only tables that can affect the count.
- Without `scheduleRxQueriesOn`, subscription looks up `Schedulers.io()`. An `RxJavaPlugins` IO handler
  installed after setup now applies.

## Drivers and connections

- With WAL and readers, another thread sees the last committed data instead of waiting. Read uncommitted changes
  inside the transaction on its thread. Review [durability and backups](database-upgrade.md#files-on-disk).
- A corrupt database throws and keeps its files. Legacy deleted and recreated it. Decide how to recover.
- Waiting longer than `connectionPoolTimeout` (30 seconds by default) for another thread's connection throws
  `SQLException`. Shorten transactions or adjust the timeout.
- Check [driver differences](setup.md#choose-a-driver) for exception types, ICU case folding, Android functions
  and collations. On the framework driver before API 28, a row larger than the cursor window (about 2 MB)
  throws `SQLiteException` where legacy read NULLs. Select fewer columns or evaluate the bundled driver.
- Each framework connection captures the locale when opened. After a locale change, `LOCALIZED` sorting can
  differ across connections until the app restarts.

## Values and SQL text

- Stored Booleans read true for any nonzero value. Legacy generated readers accepted only 1. Store 0 for false.
- A required scalar read of NULL throws `android.database.SQLException` where legacy returned zero or null.
  Select nullable when NULL is possible.
- Entity reads now pass SQL NULL to nullable `@DbValueToObject` decoders just like column selections.
  Return null explicitly if that is the intended result.
- Encoding `Float` or `Double` NaN throws `IllegalArgumentException`. Handle NaN before building SQL values.
- `takeFirst()` preserves LIMIT and OFFSET. With `LIMIT(0)` it returns a plan whose result is null.
- Update SQL assertions for quoted, qualified names (`"main"."book"`), empty `IN ()` instead of bound `'0'`,
  and bound arguments to `REPLACE`, `TRIM`, `FORMAT` and `GROUP_CONCAT`. View definitions use literals, so
  remove `asColumn` workarounds. Remove empty aliases unless an empty column name is intended.

## Release and diagnostics

- The default downgrade drops newer views as well as tables.
- Remove standalone transaction control from migration scripts. Savepoints still work. With migration testing
  disabled, publication now uses the declared version and rejects a previously released version.
  [Review the installed database upgrade](database-upgrade.md).
- `Logger.logQueryTime` is gone. With logging enabled, the `logDebug` messages include the time of each query and
  statement. Time queries in the caller if code needs the value, for example for metrics.
- Entity result singletons are data objects. Update tests or parsers that expect the old `toString()` output,
  such as for `EntityInsertResult.Ignored`, which now prints `Ignored`.
