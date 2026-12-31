# Raw SQL and custom functions

Use [typed statements](statements.md) when possible. Bind values and declare which tables the SQL reads or changes.

## Contents

- [Raw fragments and functions](#raw-fragments-and-functions)
- [Raw SELECT](#raw-select)
- [Raw INSERT, UPDATE and DELETE](#raw-insert-update-and-delete)
- [What has no DSL](#what-has-no-dsl)

## Raw fragments and functions

When the DSL lacks a construct, write a raw fragment with its result type and bound arguments:

```kotlin
val recent = "${BOOK.ID} > (SELECT max(id) - ? FROM book)".expr(SqlType.BOOLEAN, 100L)
  .observes(BOOK)

val ROUND = scalarFunction("round").readAs(SqlType.DOUBLE.nullable)
val averageRounded = ROUND(AVG(BOOK.PAGES), 1)

val INSTR = scalarFunction("instr").readAs(SqlType.LONG.nullable)
val hasColon = INSTR(BOOK.TITLE, ":") GREATER_THAN 0L
```

- `"sql".expr(SqlType.X, args…)`: the text is used as an operand, parenthesized; `?` placeholders bind the arguments
  in order (native values: `10L`, not `"10"`). `SqlType` gives the result: `BOOLEAN` for predicates, `LONG`, `INT`,
  `STRING`, `DOUBLE`, `BYTE_ARRAY`, `NUMBER` (read-only, `Long` or `Double` per value), generated
  `SqlType.<TRANSFORMED>`, and `.nullable` of each.
- Interpolating a generated field renders its quoted, qualified name (`"${BOOK.TITLE}"` → `"book"."title"`, or the
  alias of an aliased occurrence). A computed expression without values renders as a parenthesized operand
  (`"${BOOK.ID + BOOK.AUTHOR} * 2"` → `("book"."id" + "book"."author") * 2`); its tables are not observed, so declare
  an interpolated subquery's with `.observes(…)`. An expression holding values or parameters renders `{…}` after its
  SQL (`("book"."id" + ?) {value}`), which SQLite rejects when prepared; pass it as a typed operand or bind the values
  as raw arguments instead. Never interpolate values.
- An interpolated subquery renders on its own: it has no automatic joins, so a field of a table it does not join refers
  to the enclosing query; join explicitly. To read a common table expression from it, name it with `query AS "name"`.
  An alias does not name it, and without a name the text fails with `no such table: {cte1}`.
- `row[expression]` of an unselected expression fails naming it with the same text:
  `("book"."id" + ?) {value} was not selected`. Bound values are never written out.
- A raw fragment is assumed to read only the query's own tables. Declare others with `.observes(TABLE, …)` so observed
  queries re-run when they change.
- `scalarFunction(name).readAs(type)` declares an SQLite built-in the DSL does not wrap (`round`, `instr`, `date`,
  `strftime`, `json_extract`, `random`, …) or a function the driver registers; call it like a function with
  expressions or host values. Declare it once as a top-level or object property. `.observes(…)` declares tables the
  function reads.
- Prefer a typed expression whenever one exists: raw text is not checked, and SQLite reports its mistakes only when
  the statement is prepared.

## Raw SELECT

For prefix matching, use the [escapeLike helper](queries.md#filtering-grouping-ordering-pagination) to escape
`!`, `%` and `_` before appending the wildcard.

```kotlin
data class TitleMatch(val id: Long, val title: String)

val matches: List<TitleMatch> = SELECT
  .RAW("SELECT id, title FROM book WHERE title LIKE ? ESCAPE '!' ORDER BY title", "${prefix.escapeLike()}%")
  .observes(BOOK)
  .readAs(SqlType.LONG, SqlType.STRING)
  .mapTo(::TitleMatch)
  .execute()

val pages: Long? = SELECT.RAW("SELECT max(pages) FROM book")
  .readAs(SqlType.LONG.nullable)
  .takeFirst()
  .execute()

val columns = SELECT.RAW("PRAGMA table_info(book)").useRows { rows ->
  buildList {
    while (rows.step()) {
      add(rows.read(1, SqlType.STRING))
    }
  }
}
```

- `SELECT.RAW(sql, args…)` binds the arguments to `?` in order as native values; infix `SELECT RAW "…"` is for text
  without arguments.
- `.observes(TABLE, …)` declares the tables it reads: then `observe()` is a live stream like a typed query's. Without
  it, `observe()` runs once (`Single`/`Maybe`, or the coroutine `await()`). Raw text that reads no tables declares
  none.
- `readAs(type)` reads one column, `readAs(a, b, …)` up to nine columns as `Row2`…`Row9`, by position. A field can
  lend its reader and nullness: `readAs(BOOK.STATUS)`. Each execution checks that the column count matches. Then
  `mapTo(::Dto)`, `execute()`, `takeFirst()`, `useRows`, `compile()`, `observe()`.
- Without `readAs`, read rows inside `useRows { rows -> }`: `rows.step()` advances (forward only),
  `rows.read(index, SqlType.X)`, `rows.isNull(index)`, `rows.columnType(index)`, `rows.columnCount`,
  `rows.columnName(index)`. Rows exist only inside the block.
- A connection keeps the columns of `*` that it first prepared: name the columns of a table altered at runtime.
- Raw SQL names tables and columns itself. Interpolate generated fields for typo-proof names only in typed raw
  fragments ([examples](#raw-fragments-and-functions)). In whole raw statements write plain SQL.
- Reading a view through raw SQL quotes its dotted column names: `SELECT "author.name" FROM book_card`
  ([views.md](views.md#columns-and-names)).

## Raw INSERT, UPDATE and DELETE

```kotlin
INSERT.RAW("INSERT INTO book (title, pages, author) VALUES (?, ?, ?)", "Dune", 412, authorId)
  .notifies(BOOK)
  .execute()

UPDATE.RAW("UPDATE book SET pages = pages + ? WHERE author = ?", 10, authorId)
  .notifies(BOOK)
  .execute()

DELETE.RAW("DELETE FROM book WHERE author = ? AND pages < ?", authorId, 10)
  .notifies(BOOK)
  .execute()
```

- `.notifies(TABLE, …)` names the generated tables the statement changes; undeclared changes notify nothing. Tables
  that `ON DELETE CASCADE` or registered [triggers](triggers.md) reach from them are added, whatever the statement
  does. Tables without generated code cannot be observed.
- A conflict clause goes into the text (`UPDATE OR IGNORE …`).
- Terminals as for typed statements: `execute()`, `compile()`, `usingConnection`, `await()`, `observe()`.

## What has no DSL

| Need | Use |
| --- | --- |
| `RETURNING` | read back with a query; the new row's ID with `readRowId()` |
| UPSERT on a partial index or an expression (`ON CONFLICT (x) WHERE …`) | raw INSERT |
| Recursive CTE, reading a `PRAGMA` | raw SELECT |
| `ATTACH`, setting a `PRAGMA` | `configureConnection` runs on every connection. A raw statement reaches one. |
| DDL | Use models, indexes, [full-text indexes](full-text-search.md) and [triggers](triggers.md). |
| `UPDATE … FROM`, `NULLS FIRST/LAST`, named windows | subqueries, `CASE` in `ORDER_BY`, or raw SQL |

Other virtual tables are [unsupported](migrations.md). For full-text indexes use
[`rebuild()`, `optimize()` and `integrityCheck()`](full-text-search.md#search). Send other commands such as FTS5
`automerge` by raw INSERT into the index. Reapply settings when a migration recreates the index. The build warns
when this happens. Prefer `ORDER_BY` with `BM25` weights because changing the index's `rank` setting affects `RANK`.
