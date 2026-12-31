---
name: sqlitemagic
description: >-
  Write or review SqliteMagic 3 consumer code for Android, Kotlin Multiplatform and desktop. Use for projects
  importing com.siimkinks.sqlitemagic, including setup, models, SQL DSL queries, writes, search, reactive screens,
  transactions, tests and schema migrations. Also use for requests like "store this", "query the db" or
  "make it reactive" in a SqliteMagic app. Use sqlitemagic-upgrade for ports from 2.x or 0.x. Excludes work
  on SqliteMagic itself.
---

# Using SqliteMagic 3

KSP generates the schema, typed tables, entity operations and migrations from annotated Kotlin classes.
Check the project's plugin version, driver, adapter and nearby models before choosing an API. Follow local style.
If examples disagree with the project's compiled API or generated sources, use the project's version.

For working examples, see the [sample app](https://github.com/SiimKinks/sqlitemagic/tree/3.x/sqlitemagic-sample).
Read only the references needed for the task.

## Find the relevant reference

| Task | Read |
| --- | --- |
| Gradle, drivers, initialization, connection settings, modules, logging | [Setup](references/setup.md) |
| KMP, desktop, Swift, app groups, platform exceptions | [Shared and desktop](references/platforms.md) |
| Tables, IDs, defaults, transformers, embedded values, indexes, generated code | [Models](references/models.md) |
| Related objects, shallow reads, foreign keys, cascades | [Relationships](references/relationships.md) |
| Insert, update, persist, delete, bulk writes, replaceAll | [Entity operations](references/entity-operations.md) |
| SELECT, mapping, joins, pagination, terminals, compiled plans | [Queries](references/queries.md) |
| Subqueries, derived sources, asList, query blocks, CTEs, compounds | [Nested queries](references/nested-queries.md) |
| Predicates, NULL, arithmetic, aggregates, windows, CASE, CAST, text | [Expressions](references/expressions.md) |
| Typed INSERT, UPSERT, UPDATE, DELETE | [Statements](references/statements.md) |
| SQL fragments, custom functions, raw queries and writes | [Raw SQL](references/raw-sql.md) |
| FTS5, FTS4, MATCH, ranking, snippets, index commands | [Full-text search](references/full-text-search.md) |
| Define and read a SQLite view | [Views](references/views.md) |
| Register triggers, RAISE, notifications | [Triggers](references/triggers.md) |
| Observe changes or run once with coroutines or RxJava | [Reactive adapters](references/reactive.md) |
| Atomic work, threads, connections and errors | [Transactions](references/transactions.md) |
| Change a released schema, generate and test a migration | [Migrations](references/migrations.md) |
| Run database tests without a device | [Testing](references/testing.md) |
| Optimize reads, writes and observation | [Performance](references/performance.md) |
| Review changed code | [Review checklist](references/review-checklist.md) |

## Workflow

1. Edit models first, then build the affected module so KSP regenerates the API. Check names and types under
   `build/generated/ksp/<target-or-variant>/kotlin/com/siimkinks/sqlitemagic/`. A nullable generated ID can
   select as non-null. Never edit generated sources, schema snapshots or debug migration scripts.
2. Select only what the caller uses. Filter, order, group and paginate in SQL. Use `count()` for a count and
   `EXISTS` or `takeFirst()` on a non-null field for existence. A nullable first value cannot distinguish a
   missing row from SQL NULL.
3. Build the changed source sets. In tests, prepare each changed DSL query and statement with `compile()`
   where supported. This catches ambiguous joins, missing fields and outer-join nullability errors without a
   database. Test the plan the caller uses. A `count()` plan can skip entity joins and row mapping.
   Verify results, writes and view definitions on SQLite with [testBuilder](references/testing.md).
4. For a shipped schema, [preview the migration](references/migrations.md), resolve warnings, raise
   `@Database(version)` and run `migrate<Variant>Db` (`migrateDb` for shared or desktop modules). Review and test
   the generated release SQL. A version bump alone leaves existing tables unchanged.
5. Apply the [review checklist](references/review-checklist.md) sections relevant to the change.

## Models, queries and writes

- **Model required values as non-null.** Prefer immutable data classes with `@Id val id: Long? = null` for
  generated IDs, related models for references and `@Embedded` for value objects. Kotlin defaults construct
  new objects. SQL defaults fill omitted columns. Store enums with stable assigned codes, never ordinals.
  Preserve existing encodings for released data. See [models](references/models.md).

- **Chain or assign every query clause.** Queries are immutable. Use SQL order, then final configuration
  (`queryDeep()`, `readAs`, `mapTo`, `usingConnection`), then a terminal. Reuse the same instance of each
  alias, selected expression, parameter, CTE and derived source.
- **Match the file's syntax.** Prefer infix in new files. Kotlin infix operators share precedence, so write
  `WHERE ((BOOK.PAGES GREATER_THAN 300) AND (BOOK.TITLE LIKE "K%"))`.
  The fluent equivalent is `.WHERE(BOOK.PAGES.GREATER_THAN(300).AND(BOOK.TITLE.LIKE("K%")))`.
- **Bind values.** Pass Kotlin values directly, e.g. `BOOK.STATUS IS BookStatus.PUBLISHED`. Use `asValue()`
  for a standalone expression such as `IFNULL(AUTHOR.NICKNAME, "Anonymous".asValue())`. Bind raw SQL arguments
  with `?`. Never interpolate user values. Declare tables read with `observes` and changed with `notifies`.
- **Handle SQL NULL where it arises.** Lift non-null fields selected through an outer join with `.nullable()`.
  Test NULL with `IS_NULL()`. Use `IFNULL`, `COALESCE` or `?:` for a fallback. Avoid `!!`.
- **Choose the write by scope.** Change a column with `UPDATE TABLE BOOK SET (BOOK.PAGES to BOOK.PAGES + 1)`.
  Batch objects with `Books.insert(list)` or a transaction. Use `replaceAll` only for a complete set within
  its deletion scope. It deletes missing rows. See [entity operations](references/entity-operations.md).
- **Keep blocking work off the UI thread.** Use coroutine `await()`, `observe()` or `withTransaction`.
  Subscribe to RxJava writes with `subscribeOn(Schedulers.io())`. Observers see changes after commit.
  Check [driver support](references/setup.md#choose-a-driver) before using newer SQLite features.
  For Android driver errors catch `android.database.SQLException` around the operation you can recover from.
  Catch `androidx.sqlite.SQLiteException` in common or desktop-only code. A plain JVM module consumed by
  Android needs [different handling](references/platforms.md#shared-and-desktop-modules).

## Example schema

References use this schema; names are illustrative. Generated objects are `AUTHOR` and `BOOK`
(`import com.siimkinks.sqlitemagic.BookTable.Companion.BOOK`), with fields such as `BOOK.TITLE`, `BOOK.AUTHOR` (the
foreign key, a `Long`) and `BOOK.STATUS`.

```kotlin
@Table
data class Author(
  @Id val id: Long? = null,
  val name: String,
  val nickname: String? = null
)

@Table
data class Book(
  @Id val id: Long? = null,
  val title: String,
  val pages: Int,
  @Index
  @ForeignKey(onDelete = CASCADE)
  val author: Author,
  val editor: Author? = null,
  @Column(defaultValue = "0")
  val status: BookStatus = BookStatus.DRAFT
)

enum class BookStatus(val code: Int) {
  DRAFT(0),
  PUBLISHED(1)
}

@ObjectToDbValue
fun bookStatusToDb(value: BookStatus): Int = value.code

@DbValueToObject
fun bookStatusFromDb(value: Int): BookStatus = BookStatus.entries.first { it.code == value }
```

`Book` reaches `Author` along two relationships, `author` and `editor`, so a query over `BOOK` that uses `AUTHOR.NAME`
must join the intended path. See [joins and aliases](references/queries.md#joins-and-aliases).

Return reusable queries from a repository or model companion so callers can execute, observe or count them.
The examples in the references use this companion inside `Book`.

```kotlin
companion object {
  fun byAuthor(authorId: Long) = (
      SELECT
          FROM BOOK
          WHERE (BOOK.AUTHOR IS authorId)
          ORDER_BY BOOK.TITLE.ASC()
      )

  val COUNT = (SELECT FROM BOOK).count()
}
```

## Imports

Relative to `com.siimkinks.sqlitemagic`, use these packages.

- **Root** — `SELECT`, `WITH`, SQL functions, `AND`, `OR`, extensions such as `mapTo` and `insert`, generated
  `Books` and `BookTable.Companion.BOOK`. Import arithmetic operators such as `plus` and the top-level `SET`
  for numeric assignments. A missing `SET` import can look like a type mismatch. Members such as `WHERE`,
  `ORDER_BY`, `ASC()` and `nullable()` need no import. If a DSL call is unresolved, check for a missing
  top-level import before switching to raw SQL.
- **Models** — `.annotation` for `Table`, `Id` and `ForeignKeyAction.CASCADE`, `.annotation.transformer` for
  `ObjectToDbValue` and `DbValueToObject`, `.entity` for `EntityInsertResult` and `EntityPersistResult`.
- **Conflicts** — `.ConflictAlgorithm.Companion` for constants such as `CONFLICT_IGNORE`. Their values match
  Android's `SQLiteDatabase.CONFLICT_*`.
- **Adapters** — Import `observe` from `.coroutines`, `.rxjava3` or `.rxjava2`. For coroutines, also import
  `await`, `runQuery` and other operators as needed. RxJava exposes `runQuery` and related operators as members.
