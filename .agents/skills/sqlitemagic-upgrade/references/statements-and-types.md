# Legacy → new statements, views and types

Whole raw SQL, UPDATE/DELETE, views, compiled plans and declared types, row reading, loggers, generated code, and
what was removed. Query shapes are in [queries.md](queries.md); dependencies, drivers and adapters in
[setup.md](setup.md).

Examples assume generated `AUTHOR` and `BOOK` tables with `Author` and `Book` models; names are illustrative.
"Legacy" covers both of the old DSL's forms: Kotlin infix (`SELECT FROM AUTHOR WHERE (…)`) and the Java-style
fluent builders (`Select.from(AUTHOR).where(…)`). "New" shows the infix form and the dot-call form where they
differ. Keep whichever style the call site already uses.

## Contents

- [Whole raw queries and statements](#whole-raw-queries-and-statements)
- [UPDATE and DELETE](#update-and-delete)
- [Views](#views)
- [Plans, observation and declared types](#plans-observation-and-declared-types)
- [Reading rows without Cursor](#reading-rows-without-cursor)
- [Logger, generated code and models](#logger-generated-code-and-models)
- [Removed without replacement](#removed-without-replacement)

## Whole raw queries and statements

```kotlin
// Legacy
Select.raw("SELECT id, name FROM author WHERE id > ?").from(AUTHOR).withArgs("10").execute()   // Cursor
SELECT RAW "SELECT id FROM author WHERE id > ?" FROM AUTHOR WITH_ARGS arrayOf("10")
Update.table("book").set("count", "1").where("id = ?", "2").execute()
UPDATE TABLE "book" SET ("count" to "1") WHERE ("id=?" to arrayOf("2"))
Delete.from("legacy_log").where("id = ?", "5").execute()

// New
SELECT.RAW("SELECT id, name FROM author WHERE id > ?", 10L).observes(AUTHOR).useRows { rows -> … }
SELECT.RAW("SELECT id, name FROM author WHERE id > ?", 10L)
    .observes(AUTHOR)
    .readAs(SqlType.LONG, SqlType.STRING.nullable)
    .mapTo(::AuthorName)
    .execute()
UPDATE.RAW("UPDATE book SET count = ? WHERE id = ?", 1, 2L).notifies(BOOK).execute()
DELETE.RAW("DELETE FROM legacy_log WHERE id = ?", 5L).execute()
```

- Arguments go into `RAW` as native values; infix `SELECT RAW "SELECT 1"` remains for text without arguments.
- `.from(tables)`/`FROM tables` on a raw query becomes `.observes(…)`, a dot-call taking the tables as arguments:
  `FROM arrayOf(A, B)` becomes `.observes(A, B)`, and a collection
  `.observes(tables.first(), *tables.drop(1).toTypedArray())`. Without it, `observe()` runs once (`Single`/`Maybe`)
  instead of streaming. Like every `observe()`, the raw one is imported from the adapter's package
  ([setup](setup.md#reactive-adapters)).
- A raw query without `readAs` has no `execute()`; read its rows with `useRows { rows -> }`
  ([Reading rows without Cursor](#reading-rows-without-cursor)), or read typed rows by position with `readAs(…)` (a
  column count other than `readAs`'s width fails each execution).
- `UPDATE.RAW`/`DELETE.RAW` declare changed tables with `.notifies(TABLE)`; legacy's string table name is gone. A
  conflict algorithm goes into the text (`UPDATE OR REPLACE …`).
- A raw condition on a generated table stays typed: `WHERE ("pages < ?" to arrayOf("100"))` becomes
  `WHERE ("pages < ?".expr(SqlType.BOOLEAN, 100))`.

## UPDATE and DELETE

```kotlin
// Legacy
Update.table(BOOK).set(BOOK.TITLE, "Foo").where(BOOK.ID.`is`(77L)).execute()
UPDATE WITH_CONFLICT_ALGORITHM CONFLICT_IGNORE TABLE BOOK SET (BOOK.TITLE to "Dune")
Update.withConflictAlgorithm(CONFLICT_IGNORE).table(BOOK).setNullable(BOOK.SUBTITLE, null)
Delete.from(BOOK).where(BOOK.ID.isNot(77L).and(BOOK.TITLE.`is`("Foo"))).execute()

// New
UPDATE.TABLE(BOOK).SET(BOOK.TITLE, "Foo").WHERE(BOOK.ID IS 77L).execute()
UPDATE OR CONFLICT_IGNORE TABLE BOOK SET (BOOK.TITLE to "Dune")
UPDATE.OR(CONFLICT_IGNORE).TABLE(BOOK).SET(BOOK.SUBTITLE, null)
DELETE.FROM(BOOK).WHERE((BOOK.ID IS_NOT 77L) AND (BOOK.TITLE IS "Foo")).execute()
```

- `UPDATE TABLE BOOK SET (…) WHERE (…)` and `DELETE FROM BOOK WHERE (…)` keep their infix spelling.
- `setNullable(column, value)` becomes `SET(column, value)`; `SET` accepts null where the column's input type does.
- `SET_NULL BOOK.TITLE` (new) writes SQL NULL to any column, bypassing the encoder; SQLite decides the outcome.
- An expression value must decode to the target's type; any numeric expression fits a numeric target. A NOT NULL
  target rejects a nullable expression at compile time (including `/` and `%` results): wrap it in
  `IFNULL`/`COALESCE`, which replaces legacy `toNotNullable()`.
- Targets are unaliased: `UPDATE TABLE (BOOK AS "b")` is rejected when built. Every SET/WHERE field must belong to the
  target; a correlated subquery aliases its inner occurrence.
- `usingConnection(…)` comes after the last clause: legacy `Delete.from(T).usingConnection(c).where(…)` becomes
  `DELETE.FROM(T).WHERE(…).usingConnection(c)`.
- `compile()` returns `CompiledMutation` (legacy `CompiledUpdate`/`CompiledDelete`); `execute()` is `Int` and
  `observe()` (imported from the adapter's package) a cold `Single<Int>`, as before.

## Views

```kotlin
// Legacy
@ViewQuery
val QUERY = (
    SELECT COLUMNS arrayOf(
      TODO_LIST.all() AS "todo_list",
      (SELECT COLUMN count() FROM TODO_ITEM
          WHERE ((TODO_ITEM.COMPLETED IS asColumn(false)) AND (TODO_ITEM.LIST IS TODO_LIST.ID)))
        .toColumn("items_count")
    )
        FROM TODO_LIST
        ORDER_BY TODO_LIST.NAME.asc()
    )
  .compile()

// New
@ViewQuery
val QUERY = (
    SELECT.COLUMNS(
      TODO_LIST,
      (SELECT COLUMN COUNT() FROM TODO_ITEM
          WHERE ((TODO_ITEM.COMPLETED IS false) AND (TODO_ITEM.LIST IS TODO_LIST.ID)))
        .asScalar() AS "items_count"
    )
        FROM TODO_LIST
        ORDER_BY TODO_LIST.NAME.ASC()
    )
```

- `@ViewQuery` holds the `SelectQuery` itself; drop `.compile()` (a compiled value fails processing) and any
  `usingConnection`. A Java `@View` model's query is Kotlin DSL now, so convert that view to Kotlin.
- Values in a definition render as SQL literals, so plain values replace `asColumn(…)` there. Raw expressions in a
  definition write constants into the text: SQLite rejects view parameters.
- A table- or view-typed property reads the entity value of the occurrence its key names: `TODO_LIST` fills
  `@ViewColumn("todo_list")`, and an alias (`TODO_LIST AS "list"`, used in `FROM`, the joins and `COLUMNS`) fills
  another key. Write legacy `TABLE.all() AS "key"` as that occurrence, and an outer-joined block as `TABLE.nullable()`
  into a nullable property. A legacy `AUTHOR.all() AS "writer"` over an automatically joined author needs an explicit
  aliased join: `val writer = AUTHOR AS "writer"`, then `INNER_JOIN writer ON (BOOK.AUTHOR IS writer.ID)` and
  `writer` among the values (`LEFT_JOIN` and `writer.nullable()` for a nullable relationship). `all()` selects plain
  columns only; it does not fill such a property, and the view fails when it is created. A view whose only property
  is an entity is `SELECT FROM TABLE`.
- The entity joins its relationships itself: drop related tables selected only to fill them, and add `queryDeep()` to
  the definition to read in full the ones otherwise built from their IDs. Its own columns keep `key.column` names;
  its relationships' columns are named by path (`key.relationship.column`).
- A scalar property reads a column the definition selects itself, never one inside an entity: a `SELECT FROM TABLE`
  definition read by scalar `@ViewColumn("table.column")` keys becomes `SELECT.COLUMNS(TABLE.all()) FROM TABLE`.
- Two columns of one name fail when the view is created, naming both: a legacy view selecting `BOOK.all() AS "book"`
  and `BOOK.TITLE` becomes `BOOK` and `BOOK.TITLE`, which both export `book.title`. Alias the scalar
  (`BOOK.TITLE AS "title"`) and change its `@ViewColumn` key to `title`
  ([behavior](behavior.md#subqueries-and-views-reject-repeated-column-names)).
- View columns are named by qualified names (`book.title`) or `AS` aliases. The example's view columns change from
  `id`, `name` to `todo_list.id`, `todo_list.name`, so databases already installed need a schema upgrade before the
  view can be read; see [behavior](behavior.md#view-columns-have-qualified-names), which also covers raw SQL over
  views and `@ViewColumn` keys.

## Plans, observation and declared types

| Legacy | New |
| --- | --- |
| `CompiledSelect<T, S>` | `CompiledSelect<T>` |
| `CompiledFirstSelect<T, S>` | `CompiledFirst<T>` |
| `CompiledCountSelect<S>` | `CompiledCount` |
| `CompiledCursorSelect<T, S>` | `CompiledSelect<T>` read with `useRows { rows -> }`; see [Reading rows without Cursor](#reading-rows-without-cursor) |
| `CompiledRawSelect`, `CompiledObservableRawSelect` | `SELECT.RAW(…).useRows { rows -> }` for run-time columns, or read plans after `readAs` (the new generic `CompiledRawSelect<T, O>` is the list plan after `readAs`, so a legacy annotation fails on type arguments) |
| `CompiledUpdate`, `CompiledDelete` | `CompiledMutation` |
| `compiled.takeFirst()`, `compiled.count()` | `query.takeFirst()`, `query.count()`: create each plan from the query |
| `Expr` | `SqlExpression<Boolean, SqlNullable, Boolean?>`; `IS_NULL()`: `SqlExpression<Boolean, Required, Boolean>` |
| `OrderingTerm` | `Ordering` |
| `Select.From<…>`, `Select.Where<…>`, … | inferred stage types, or `SelectQuery<T, S>` after final configuration |
| `NotNullable`, `Nullable` markers | `Required`, `SqlNullable` |
| `Column<T, R, ET, P, N>`, `NumericColumn<…>`, `UniqueNumericColumn<…>`, `BooleanColumn<…>`, `UniqueBooleanColumn<…>`, `ComplexColumn<…>`, `ComplexNumericColumn<…>` | generated `Column<…>`/`UniqueColumn<…>` (seven type parameters); let them be inferred |
| `FunctionColumn<…>`, `RawColumn<…>`, `SelectionColumn<…>` | `SqlExpression<…>`; let it be inferred |
| `val starter: Select<Select.SelectN> = SELECT` | `val starter = SELECT` |
| `Query.Mapper` | removed: map with `readAs`/`mapTo`, or read rows with `useRows` |

- `S` in `SelectQuery<T, S>` is the selection: `EntitySelection<Author>`, `ScalarSelection<Long, Required, Long>`
  (decoded type, SQL nullness, result), `RowSelection<Row2<Long, String>, Row2<Long, String?>>` (decoded types,
  result), `RowSelection<SelectedRow, SelectedRow>`. When a type must be written, copy the IDE's inferred type rather
  than reconstructing it.
- Observation operators are unchanged members of the observed query: `runQuery()`, `runQueryOnce()`,
  `runQueryOrDefault(…)`, `isZero()`, `isNotZero()` need no import. Their types moved to the adapters, and count
  streams lost the `OrDefault` forms and their `runQueryOnce()` returns `Single<Long>`
  ([setup](setup.md#reactive-adapters)).
- New: named parameters, `AUTHOR.NAME.asParameter("name")`, bound per plan with `compiled.bind(name TO "Ada")`.

## Reading rows without Cursor

Every `Cursor` API is gone. Read rows lazily inside a block instead; the rows are valid only inside it and can be
iterated once:

```kotlin
// legacy
val compiled = (SELECT FROM BOOK).toCursor()
val cursor = compiled.execute()
try {
  while (cursor.moveToNext()) {
    show(compiled.getFromCurrentPosition(cursor))
  }
} finally {
  cursor.close()
}

// new
(SELECT FROM BOOK).useRows { books -> books.forEach(::show) }

// raw SQL whose columns are known only when it runs
SELECT.RAW("PRAGMA table_info(book)").useRows { rows ->
  while (rows.step()) {
    show(rows.read(1, SqlType.STRING))
  }
}
```

| `Cursor` | raw `useRows { rows -> }` |
| --- | --- |
| `moveToNext()` | `rows.step()`, forward only |
| `getLong(i)`, `getString(i)`, … | `rows.read(i, SqlType.LONG)`, `rows.read(i, SqlType.STRING.nullable)`, … |
| `isNull(i)`, `getType(i)` | `rows.isNull(i)`, `rows.columnType(i)` |
| `getColumnCount()`, `getColumnName(i)` | `rows.columnCount`, `rows.columnName(i)` |
| `getColumnIndex(name)` | none: select the columns in a known order, or search `columnName(i)` once before the loop |

`useRows` exists wherever `execute()` returns a list: on queries, `compile()`d plans and raw queries after
`readAs`. Observing a `Cursor` (`observe()` of a `toCursor()` plan or of a raw query, read with `runQuery()`,
`runQueryOnce()` and their `OrDefault` forms) has no replacement: observe a list query, or run `useRows` when
notified.

## Logger, generated code and models

- `Logger`: delete overrides of `logQueryTime(…)`, `logWarning(message)` and the one-argument `logError(message)`
  ("overrides nothing"). Keep `logDebug(message)` and `logError(message, throwable)`.
  See [query timing](runtime.md#release-and-diagnostics) if you used the old callback for metrics.
- Regenerate with the new processor. Generated DAOs now live in `com.siimkinks.sqlitemagic`; only code that calls a
  DAO directly (normally tests) changes its import.
- Java models, their persisted members and external transformer functions must be public.
- `BooleanTransformer` is removed: `Boolean` is a built-in column type, stored as before. Code that called it converts
  directly (`if (value) 1 else 0`, `value != 0`).
- Hand-built `Table`/`Column` instances, generated readers and adapters are generated-code API: add
  `@file:OptIn(InternalSqliteMagicApi::class)` (`import com.siimkinks.sqlitemagic.internal.InternalSqliteMagicApi`), or
  better, use generated tables. Runtime helpers that generated code used, such as `SqlUtil` and `GeneratedView`, moved
  to `com.siimkinks.sqlitemagic.internal` or became internal, and `GeneratedDatabase` members need the same opt-in.
- The runtime's `migration.MigrationDatabase` is gone; `MigrationExecutor` runs on a `SQLiteConnection`. Apps use the
  generated migrations and the `migration-testing` helper instead ([database-upgrade](database-upgrade.md)).
- Entity `byColumn(…)` takes the generated unique column of the entity's own table, as before; a unique column of
  another table fails at the call, and a hand-written `Unique` no longer compiles.
- `@Column(onDeleteCascade = true)` becomes `@ForeignKey(onDelete = CASCADE)` on the same property, with imports of
  `annotation.ForeignKey` and `annotation.ForeignKeyAction.CASCADE`. The foreign key stays the same when the
  relationship is handled recursively; otherwise see
  [database-upgrade.md](database-upgrade.md#what-changes-in-the-schema).

## Removed without replacement

- Lowercase builders and companions: `Select.from/column/columns/distinct/raw`, `Update.table`, `Delete.from`,
  `.where`, `.orderBy`, … (use the uppercase forms above).
- `JOIN` and `LEFT_OUTER_JOIN` spellings, `toNotNullable()`, `inTable()`, `asRawColumn`, `WITH_ARGS`,
  `WITH_CONFLICT_ALGORITHM`, `toColumn`, `toTable`.
- String table and column names inside UPDATE/DELETE (`UPDATE TABLE "book"`, `SET ("title" to "x")`,
  `WHERE ("sql" to args)`): use whole raw statements or raw expressions.
- `Query.Mapper`, `GeneratedDatabase.columnForValue`, `Logger.logQueryTime`.
- Positional `Cursor` access (`moveToPosition`, moving backwards, `CursorAdapter`) and `Cursor` streams: read a list
  with `execute()` or rows with `useRows`.
- Java-facing query API: port query-building Java code to Kotlin.
