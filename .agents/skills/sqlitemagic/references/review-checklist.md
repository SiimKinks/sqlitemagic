# Review checklist

Walk this over SqliteMagic code you wrote or review. Each item names what to look for and the fix.

## Correctness

- [ ] **Discarded queries.** Chain or assign immutable query calls such as `query.WHERE(p)` and
  `query.usingConnection(c)`. Entity operation builders mutate their options. Avoid sharing them between writes.
- [ ] **Missing terminal.** An entity operation or statement without `execute()`, `await()` or a subscribed
  `observe()` never runs. An RxJava write `Single` that nobody subscribes to never runs; one subscribed twice runs
  twice.
- [ ] **Kotlin precedence.** Every comparison inside `AND`/`OR` and every `BETWEEN` on the right of a Boolean
  operator is parenthesized; `p AND q OR r` means `(p AND q) OR r`, left to right.
- [ ] **NULL comparisons.** No `x IS null`-style intent: use `IS_NULL()`/`IS_NOT_NULL()`. `x IS_NOT v` excludes rows
  where `x` is NULL; use `x IS_DISTINCT_FROM v` when they should match. A nullable `v` is compared with
  `IS_NOT_DISTINCT_FROM`, not by branching to `IS_NULL()`.
- [ ] **Outer joins.** Non-null fields read through `LEFT_JOIN` (or nullable relationships) are selected with
  `.nullable()` (a whole table's columns with `all().nullable()`), and the DTO parameter is nullable. A table selected
  as an entity value on the NULL-extended side is `TABLE.nullable()`, read into a nullable slot or property.
  `COUNT(x)` rather than `COUNT()` counts matches of a `LEFT_JOIN`.
- [ ] **Ambiguous automatic joins.** A field of a table reached by several relationships (`book.author`,
  `book.editor`) is joined explicitly through an alias.
- [ ] **Aliases and computed values are created once** in a `val` and reused, not re-created at each use.
- [ ] **Nullable results handled.** `takeFirst().execute()` is `T?`; aggregates other than `COUNT` and `/`, `%`,
  `asScalar()` are nullable. Handled with `?:`, `IFNULL`/`COALESCE`, or `checkNotNull(…) { "why" }` — never `!!`.
- [ ] **`count()` meaning.** It counts the rows the query returns (after `GROUP_BY`, `DISTINCT`, `LIMIT`); per-group
  counts select `COUNT()` with `GROUP_BY`.
- [ ] **`SUM` vs `TOTAL`.** For no non-NULL inputs, `SUM` returns NULL and `TOTAL` returns `0.0`.
  Integer-only `SUM` is exact and can overflow. `TOTAL` uses floating point.
- [ ] **Integer division.** `INTEGER / INTEGER` truncates; cast to `REAL` for fractions.
- [ ] **Partial entities and shallow reads are not written back blindly.** Objects from `mapTo(TABLE)` or with
  ID-only related objects are written with `persist().ignoreNullValues()` only when the missing properties read
  `null`; ID-only related objects with non-null Kotlin defaults are read fully, or the columns change with an UPDATE.
- [ ] **`insert()` of an object graph with existing related rows.** It silently duplicates rows with auto-increment
  IDs and fails on app-assigned or unique ones; use `persist()`, or `handleRecursively = false`.
- [ ] **`replaceAll()` scope.** Supply the complete set for the table or the `where(…)` deletion scope.
  Never treat a failed request, partial page or incomplete search as the complete set. Empty input deletes
  every row in scope. The filter does not restrict inserts or updates.
- [ ] **Exceptions.** Expected conflicts use a conflict algorithm or catch `android.database.SQLException`
  (`androidx.sqlite.SQLiteException` in shared code), not `SQLiteConstraintException` (framework driver only). Pre-SQL
  `IllegalArgumentException`s are fixed in the query, not caught.
- [ ] **Transactions.** Multi-step writes that must be atomic are in one transaction; `inTransaction` blocks do not
  call suspend functions; `withTransaction` blocks do not call `runBlocking` or collect observed queries; no network or
  UI waits inside.
- [ ] **Results that must match.** A list and its count, or other results shown together, come from
  [one query](nested-queries.md#several-results-in-one-query) or `query { }`, not from `combine` over observed
  queries or separate reads. A `query { }` block only reads, and does no slow work.
- [ ] **Raw SQL.** Values are bound arguments, never interpolated; arguments have their storage type (`10L`, not
  `"10"`); `observes(…)`/`notifies(…)` declare every table read or changed; views' dotted column names are quoted.
- [ ] **Full-text search.** User input reaches `MATCH` through `ARTICLE_FTS.terms(input)`, so query syntax in it is
  searched as text; on Android an FTS5 index runs only on the bundled driver and an FTS4 one on either; `HIGHLIGHT`
  and `SNIPPET` of a nullable column are handled as `String?` ([full-text-search.md](full-text-search.md)).
- [ ] **Triggers.** Registered in every builder of the file; `WHEN` compares `OLD` and `NEW` with `IS_DISTINCT_FROM`;
  guards are `AFTER` with `RAISE(ABORT, …)`; a test runs each one ([triggers.md](triggers.md)).
- [ ] **Feature versions.** Window functions, `FILTER_WHERE`, `RIGHT`/`FULL` joins, row values and newer SQL functions
  are used only with the bundled driver or a `minSdk` whose SQLite has them.

## Models and schema

- [ ] Non-null properties wherever a value is required; nullable only for real absence.
- [ ] Auto-increment IDs are `@Id val id: Long? = null`; client-assigned IDs say `autoIncrement = false`.
- [ ] Enums and other custom types have one transformer pair; new enums are stored as an explicitly assigned `Int`,
  never by `ordinal`; changing the stored form, removing a constant or renaming one stored by `name` comes with an
  `UPDATE` in the release script.
- [ ] `@ForeignKey` on every relationship and ID column that must not dangle, with the `onDelete` action the feature
  needs; relationship cycles broken with `handleRecursively = false` (the referenced row is then written first).
- [ ] The columns of every foreign key lead an index; indexes on columns that frequent queries filter and sort by; no
  speculative indexes.
- [ ] A schema change to a released app comes with a raised `@Database(version)`, the generated release script, its
  reviewed warnings and a migration test ([migrations.md](migrations.md)).
- [ ] No hand edits to generated code, `db/` state or debug scripts.

## Efficiency

- [ ] No `execute().size`, `execute().isEmpty()`, `execute().first()` where `count()`, `takeFirst()` or `EXISTS` fits.
- [ ] No filtering, sorting, grouping or pagination in Kotlin over a full result.
- [ ] No query per item in a loop and no joined rows regrouped in Kotlin; joins, `IN query`, subquery columns or
  `query.asList()` instead.
- [ ] Word search over text uses a full-text index and `MATCH`; `LIKE "%term%"` scans the whole table.
- [ ] Selections match what the code reads; entity reads only where the object is needed; `queryDeep()` only where
  related values are read.
- [ ] Writes of many objects use bulk operations or one transaction; a full list from a server uses `replaceAll()`;
  column changes use UPDATE statements.
- [ ] Hot repeated queries keep a compiled plan with parameters; `asLiteral()` only for true constants.
- [ ] Observed queries are narrow, built once (not per recomposition or per item), and not combined with manual
  debouncing in the data layer.

## Style

- [ ] SQL words in SQL order, uppercase DSL calls; one style per call site (infix statement in parentheses with the
  terminal after, or a dot chain with one call per line); new statements follow the file's existing style, and infix
  where the file has none.
- [ ] Queries live next to their model (companion object) or in a repository, as functions returning queries; callers
  choose the terminal.
- [ ] Host values passed directly; `asValue()` only where an expression is required.
- [ ] Types inferred; no hand-written `SqlExpression<…>`/`SelectQuery<…>` types unless a public signature needs one.
- [ ] Blocking terminals only off the main thread; the project's reactive adapter for UI-facing code.
