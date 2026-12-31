# SQL triggers

A trigger runs statements for each row that an INSERT, UPDATE or DELETE changes. Define it with `TRIGGER` and register
it on the database connection builder.

```kotlin
// TITLE_LOG is an audit table with bookId and title columns.
import com.siimkinks.sqlitemagic.TRIGGER

val LOG_TITLE = TRIGGER("log_title") AFTER UPDATE OF BOOK.TITLE ON BOOK WHEN {
  NEW.TITLE IS_DISTINCT_FROM OLD.TITLE
} BEGIN {
  (INSERT INTO TITLE_LOG)
    .COLUMNS(TITLE_LOG.BOOK_ID, TITLE_LOG.TITLE)
    .VALUES(NEW.ID, OLD.TITLE)
}

SqliteMagic.builder(this)
  .database(SqliteMagicDatabase())
  .driver(FrameworkSQLiteDriver())
  .triggers(LOG_TITLE)
  .openDefaultConnection()
```

## When to use one

| Use | Shape |
| --- | --- |
| Audit log, sync queue | `AFTER` any event, INSERT into another table |
| Counter kept on a parent row | `AFTER INSERT` and `AFTER DELETE`, UPDATE the parent |
| `changed_at` | `AFTER UPDATE OF` the content columns, UPDATE the same row |
| Rule that spans rows or columns | `WHEN`, then `RAISE(ABORT, …)` |

When one function makes the change, a Kotlin transaction is easier to read and debug. A trigger is worth it when many
statements write the table, or when rows go through a foreign key action, which Kotlin code never sees but triggers do.
Do not use one to observe changes: `observe()` does that.

## Register

- `triggers(A, B)` or `triggers(list)`. Triggers with the same table, time and event run in this order.
- When the database opens, it is changed to store exactly the registered triggers. Adding, editing, reordering or
  removing one needs no database version and no migration.
- Register the same triggers in every builder that opens the same file. Each open makes the file match its own list.
- A module exposes its triggers as values, and the app registers them.
- Definitions must give the same SQL on every start: no timestamps or random values in the lambdas.
- Triggers that the app creates itself with raw SQL are kept.
- Registered triggers do not run during database upgrades, downgrades and `clearData()`, so data fixes in migration
  scripts do not fire them.
- Migration tests do not contain registered triggers.

## Define

- Time: `AFTER`, `BEFORE` or, on a view, `INSTEAD_OF`. Event: `INSERT`, `UPDATE`, `UPDATE OF column`,
  `(TRIGGER("t") AFTER UPDATE).OF(a, b)` or `DELETE`.
- `NEW` is the inserted or updated row and `OLD` the updated or deleted one, with the fields of the table. They work
  in `WHEN`, in the statements and in their subqueries.
- `BEGIN` returns one statement or a list of statements in execution order. This example adds a
  `val books: Int = 0` counter to `Author` and assumes separate insert and delete triggers maintain it.

  ```kotlin
  val MOVE_BOOK = TRIGGER("move_book") AFTER UPDATE OF BOOK.AUTHOR ON BOOK WHEN {
    NEW.AUTHOR IS_DISTINCT_FROM OLD.AUTHOR
  } BEGIN {
    listOf(
      UPDATE TABLE AUTHOR SET (AUTHOR.BOOKS to AUTHOR.BOOKS - 1) WHERE (AUTHOR.ID IS OLD.AUTHOR),
      UPDATE TABLE AUTHOR SET (AUTHOR.BOOKS to AUTHOR.BOOKS + 1) WHERE (AUTHOR.ID IS NEW.AUTHOR)
    )
  }
  ```

- A statement is the DSL's INSERT (UPSERT included), UPDATE or DELETE, a raw one, or `RAISE`. Do not call `execute()`.
- Values are written into the trigger as literals. Parameters are rejected, and so are arguments of raw statements
  with `?`.
- A raw statement declares the tables it changes with `notifies(…)`.

`RAISE` in a trigger rejects or skips the change:

```kotlin
val KEEP_PUBLISHED = TRIGGER("keep_published") AFTER DELETE ON BOOK WHEN {
  OLD.STATUS IS BookStatus.PUBLISHED
} BEGIN {
  RAISE(ABORT, "Published books are kept")
}
```

`RAISE(ABORT, message)` undoes the statement and makes it throw SQLite's constraint exception with the message.
`RAISE(ROLLBACK, message)` rolls the whole transaction back, `RAISE(FAIL, message)` keeps the rows already changed and
`RAISE(IGNORE)` ends the trigger without an error and skips the triggers that would run after it for the same row; in a
`BEFORE` trigger it also skips the row. To end only one trigger's work, use `WHEN` instead.

## Notifications

A write notifies the observers of its own table and of every table its triggers change, through cascades and other
triggers too. `WHEN` and the columns of `UPDATE OF` are not considered, so a query can re-run although its rows did not
change. Tables of a raw statement's `notifies(…)` are extended the same way.

A write that reports 0 changed rows still notifies when its triggers changed something: a write to a view, or a row that
is skipped after a `BEFORE` trigger wrote to another table.

## Pitfalls

- **`UPDATE OF` checks the SET list.** An entity update can assign a column its current value. Even when
  `replaceAll()` skips unchanged rows, a change to another column can cause an update that includes this one.
  Compare `OLD` and `NEW` in `WHEN` to react only to value changes.
- **Compare with `IS_DISTINCT_FROM`** when a value can be NULL: `IS_NOT` gives NULL then, and the trigger does not run.
- **A trigger that updates its own table runs again.** With triggers registered, `PRAGMA recursive_triggers` is on, and
  an endless trigger fails with "too many levels of trigger recursion". Name the columns it reacts to with `OF`, without
  the one it writes, or stop it with `WHEN`.
- **`CONFLICT_REPLACE` deletes rows**, so it runs DELETE triggers. The conflict algorithm of a write also replaces the
  ones of the statements in its triggers. `ON_CONFLICT … DO_NOTHING` keeps its meaning. `CONFLICT_ABORT` on an entity
  operation is the default and replaces nothing.
- **Foreign key actions run triggers too.** In a trigger that `SET_NULL`, `SET_DEFAULT` or an `onUpdate` action runs, a
  statement with `CONFLICT_IGNORE` or `CONFLICT_REPLACE` throws on a conflict instead. `ON_CONFLICT … DO_NOTHING` works.
- **Guard with `AFTER` and `RAISE(ABORT)`.** A `BEFORE` trigger must not change or delete the row being written: SQLite
  leaves the result undefined, and a full-text index of the table can break. A generated ID is not known yet in
  `BEFORE INSERT`.
- **`RAISE(IGNORE)` in a `BEFORE` trigger reports the row as not changed**, and entity operations act on that:
  - `insert()` throws `OperationFailedException`, `update()` returns `false` and `delete()` returns 0.
  - Bulk insert and update return `false` and undo every row.
  - `insert()` and bulk writes accept skipped rows with `CONFLICT_IGNORE`, which also hides real constraint conflicts.
    A bulk write that skips every row still returns `false` and undoes what its triggers wrote.
  - `persist()` whose update is skipped inserts the entity: that fails on the existing ID, overwrites the row with
    `CONFLICT_REPLACE`, and stores a second row when the ID is generated. Protect rows that `persist()` writes with
    `RAISE(ABORT, …)`.
  - For `replaceAll()`, a skipped insert or update throws `OperationFailedException` and rolls back the operation.
    A skipped delete leaves the row in place and does not increase `deleted`.
- **Full-text indexes** stay correct when an `AFTER` trigger changes an indexed row again. Two triggers can still leave
  the index out of date: one that puts back a row that is being deleted, and one that fails with `CONFLICT_FAIL` or
  `RAISE(FAIL)`. Check with `integrityCheck()` and repair with `rebuild()`.
- **`DEFAULT_VALUES()` is a syntax error** in a trigger. SQLite reports it when the database opens.
- **A temporary table's trigger** writes to the temporary table instead of the persistent one if both have the same
  name.
- **A trigger runs for each row.** Updating 10,000 rows takes several times longer when each inserts a log row.

SQLite checks the names in a trigger only when a statement can run it, and then every write of the table fails. Test
each trigger with one write that runs it on a real database.
