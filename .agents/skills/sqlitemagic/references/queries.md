# Queries

Use the [example schema](../SKILL.md#example-schema). See [expressions](expressions.md) for predicates and
[nested queries](nested-queries.md) for subqueries, lists, snapshots, CTEs and compounds.

## Contents

- [Shapes and results](#shapes-and-results)
- [Writing a query](#writing-a-query)
- [Entity queries](#entity-queries)
- [Columns, rows and mapping](#columns-rows-and-mapping)
- [Filtering, grouping, ordering, pagination](#filtering-grouping-ordering-pagination)
- [Joins and aliases](#joins-and-aliases)
- [Full-text search](#full-text-search)
- [Terminals](#terminals)
- [Compiled plans and parameters](#compiled-plans-and-parameters)

## Shapes and results

| Query | `execute()` returns |
| --- | --- |
| `SELECT FROM BOOK` | `List<Book>` |
| `SELECT.DISTINCT FROM BOOK` | `List<Book>`, distinct rows |
| `SELECT COLUMN BOOK.TITLE FROM BOOK` | `List<String>` (the field's type; `List<String?>` for a nullable column) |
| `SELECT DISTINCT BOOK.PAGES FROM BOOK` | `List<Int>`, distinct values |
| `SELECT.COLUMNS(BOOK.ID, BOOK.TITLE).FROM(BOOK)` | `List<Row2<Long, String>>` |
| `SELECT.COLUMNS(AUTHOR, COUNT(BOOK.ID))…` | `List<Row2<Author, Long>>` |
| `SELECT.COLUMNS(AUTHOR, books)…` | `List<Row2<Author, List<Book>>>` with [asList](nested-queries.md#lists-in-rows) |
| `SELECT.COLUMNS(BOOK.ID, AUTHOR.all())…` | `List<SelectedRow>` |
| `….mapTo(::BookRow)` | `List<BookRow>` |
| `SELECT.COLUMNS(AUTHOR.ID, AUTHOR.NAME).FROM(AUTHOR).mapTo(AUTHOR)` | `List<Author>` with null nicknames |
| `.takeFirst()` | the row type, nullable: `Book?`, `String?` |
| `.count()` | `Long`: the number of rows the query returns |

`Row2`…`Row9` are data classes with `first`…`ninth` and destructuring: `val (id, title) = row`.

## Writing a query

```kotlin
val longBooks = SELECT
  .FROM(BOOK)
  .WHERE((BOOK.PAGES GREATER_THAN 500) AND (BOOK.STATUS IS BookStatus.PUBLISHED))
  .ORDER_BY(BOOK.TITLE.ASC())
  .LIMIT(20)
  .execute()
```

- Use one clause per line. For infix syntax, wrap the statement in parentheses before calling a terminal.
  Clause order is `SELECT … FROM … JOIN … ON … WHERE … GROUP_BY … HAVING … ORDER_BY … LIMIT … OFFSET`.
- Clause arguments in infix form are parenthesized when they are expressions; a single field or value needs none
  (`LIMIT 20`, `ORDER_BY BOOK.TITLE.ASC()`). Several terms in infix form take an array:
  `ORDER_BY arrayOf(BOOK.STATUS.ASC(), BOOK.TITLE.ASC())`, `GROUP_BY arrayOf(…)`; the dot form takes varargs.
- Chain or assign each clause. After the last clause apply configuration (`queryDeep()`, `readAs` before
  `mapTo`, `usingConnection`), then a terminal.

## Entity queries

`SELECT FROM BOOK` reads whole `Book` objects, related objects included:

- A related object whose model has required properties besides its ID is loaded in full through an automatic
  `LEFT JOIN`. One whose other constructor parameters are all nullable or defaulted is built from its stored ID alone
  (a *shallow* read); add `.queryDeep()` to load such objects in full, at every depth, in the same statement.
- `queryDeep()` follows only recursively handled relationships. A `handleRecursively = false` relationship is always
  read as ID-only; join its table and select the fields the code needs.
- Use `queryDeep()` when the code reads the related objects' values; leave it off when it only needs their IDs. Read
  in full a parent that will be written back: a shallow related object holds Kotlin defaults for its other properties,
  and writing the parent writes them ([entity-operations.md](entity-operations.md#related-objects)).
- The automatic joins reuse a join the query writes itself when its `ON` is exactly `fk IS id`, so filtering on the
  related table through such a join costs nothing extra:
  `SELECT FROM BOOK INNER_JOIN AUTHOR ON (BOOK.AUTHOR IS AUTHOR.ID) WHERE (AUTHOR.NAME IS "Ada")`. A join with extra
  conditions stays as written beside the automatic one; put the filter in `WHERE`. A field reuses a join only where it
  reads the rows of its relationship path: not one that `RIGHT_JOIN` or `FULL_JOIN` keeps without the parent, and the
  `FROM` table or an earlier join, matched by the parent's own `ON`, only when the parent is an `INNER_JOIN`.
- An entity read of a table that an outer join can NULL-extend (`RIGHT_JOIN`, `FULL_JOIN`) is rejected; select the
  table as a value with `.nullable()` beside another value (see below), or select fields.

## Columns, rows and mapping

Select the values the code uses and map them where needed:

```kotlin
data class BookRow(val id: Long, val title: String, val pages: Int)

val rows: List<BookRow> = SELECT
  .COLUMNS(BOOK.ID, BOOK.TITLE, BOOK.PAGES)
  .FROM(BOOK)
  .ORDER_BY(BOOK.TITLE.ASC())
  .mapTo(::BookRow)
  .execute()

val titles: List<String> = (SELECT COLUMN BOOK.TITLE FROM BOOK).execute()
```

- `COLUMN` selects one value; `COLUMNS` two or more, as varargs (never an array). `SELECT.DISTINCT(a, b)` and
  `SELECT DISTINCT a` are the DISTINCT twins.
- `mapTo(::Dto)` maps typed rows of one to nine values to a constructor or function; parameter types must accept the
  selected types (a nullable value needs a nullable parameter). It allocates no intermediate `RowN`.
- `mapTo(BOOK)` reads a partial entity from plain fields of the table and related tables reachable through
  its relationships. Select every required property, even those with
  Kotlin defaults, or preparation fails. Include required related fields unless the ID suffices to build the
  related object. Unselected nullable properties read as `null`. Prefer DTOs for partial reads. Before writing
  back, use `persist().ignoreNullValues()` to preserve omitted nullable columns. It still writes
  [non-null defaults on shallow relationships](entity-operations.md#related-objects).
- A selected table or alias occupies one row slot and one constructor parameter, even alongside aggregates.

  ```kotlin
  data class AuthorWithCount(val author: Author, val bookCount: Long)

  val authorsWithCounts = (
      SELECT.COLUMNS(AUTHOR, COUNT(BOOK.ID))
          FROM AUTHOR
          LEFT_JOIN BOOK ON (BOOK.AUTHOR IS AUTHOR.ID)
          GROUP_BY AUTHOR.ID
      )
    .mapTo(::AuthorWithCount)
    .execute()
  ```

  Each table value follows the same [entity read rules](#entity-queries), including join reuse and
  `queryDeep()`. Values can share joins but each selects its own columns. Use `.nullable()` on the side an
  outer join can NULL-extend or preparation fails. An all-NULL row then reads as `null`.

  ```kotlin
  val editor = AUTHOR AS "editor"
  val withEditors: List<Row2<Book, Author?>> = (
      SELECT.COLUMNS(BOOK, editor.nullable())
          FROM BOOK
          LEFT_JOIN editor ON (BOOK.EDITOR IS editor.ID)
      )
    .execute()
  ```

  Here `BOOK` reuses the editor join and automatically joins the author. Both load fully because `Author.name`
  is required. Entity values support
  `DISTINCT`, `count()`, `EXISTS`, [derived sources, CTEs and compounds](nested-queries.md).
  `mapTo(BOOK)` and `INSERT … SELECT` require plain values. For a single entity use `SELECT FROM AUTHOR` or
  `SELECT COLUMN source[AUTHOR]` for a derived source, never a one-entity wide selection.
- Wide selections (any `table.all()`, or more than nine values) read `SelectedRow`; read a value with
  `row[expression]` or an entity with `row[AUTHOR]` or `row[editor.nullable()]`, using the exact instance that was
  selected (a not nullable column of `table.all().nullable()` is read with its `.nullable()`, as in
  `row[BOOK.TITLE.nullable()]`). A field reads only when it is selected itself, not as part of a selected entity:

  ```kotlin
  val bookCount = COUNT(BOOK.ID) AS "book_count"
  val namesWithCounts = SELECT
    .COLUMNS(AUTHOR.all(), bookCount)
    .FROM(AUTHOR)
    .LEFT_JOIN(BOOK)
    .ON(BOOK.AUTHOR IS AUTHOR.ID)
    .GROUP_BY(AUTHOR.ID)
    .mapTo { row -> row[AUTHOR.NAME] to row[bookCount] }
  ```

  The `row` in `mapTo { }` is valid only during the call. Unmapped `SelectedRow` results own their values.
- `readAs(SqlType.LONG)` on a one-value query replaces its reader without changing the SQL, for example to read
  arithmetic (`Number`) as `Long`.

## Filtering, grouping, ordering, pagination

- `WHERE`, `HAVING`: one predicate each; combine with `AND`, `OR`, `AND_NOT`, `OR_NOT`, `!p`
  ([expressions.md](expressions.md#predicates)). Build optional filters as a list and combine them:

  ```kotlin
  fun String.escapeLike() = replace("!", "!!")
    .replace("%", "!%")
    .replace("_", "!_")

  fun search(title: String?, status: BookStatus?): SelectQuery<Book, *> {
    val filters = listOfNotNull(
      title?.let { BOOK.TITLE LIKE "${it.escapeLike()}%" ESCAPE "!" },
      status?.let { BOOK.STATUS IS it }
    )
    return when {
      filters.isEmpty() -> SELECT FROM BOOK
      else -> SELECT FROM BOOK WHERE filters.reduce { all, filter -> all AND filter }
    }
  }
  ```

  Escape `%`, `_` and the escape character in user input that goes into a `LIKE` pattern.
- `GROUP_BY` and `HAVING` with aggregates: `SELECT.COLUMNS(BOOK.AUTHOR, COUNT()).FROM(BOOK).GROUP_BY(BOOK.AUTHOR)
  .HAVING(COUNT() GREATER_THAN 3L)`.
- `ORDER_BY` takes orderings: `x.ASC()`, `x.DESC()`; case-insensitive text with `(AUTHOR.NAME COLLATE NOCASE).ASC()`.
  Order by a unique column last when pages must be stable: `ORDER_BY(BOOK.TITLE.ASC(), BOOK.ID.ASC())`.
- `LIMIT n`, then `OFFSET m` take `Int` or `Long` and render as SQL literals. OFFSET reads and discards skipped
  rows. Use keyset pagination for deep pages.

  ```kotlin
  fun pageAfter(lastTitle: String, lastId: Long) = SELECT
    .FROM(BOOK)
    .WHERE((BOOK.TITLE GREATER_THAN lastTitle) OR ((BOOK.TITLE IS lastTitle) AND (BOOK.ID GREATER_THAN lastId)))
    .ORDER_BY(BOOK.TITLE.ASC(), BOOK.ID.ASC())
    .LIMIT(50)
  ```

  With SQLite 3.15+ (bundled driver, or API 26+) the predicate can be `row(BOOK.TITLE, BOOK.ID) GREATER_THAN
  row(lastTitle, lastId)`.

## Joins and aliases

`INNER_JOIN`, `LEFT_JOIN`, `CROSS_JOIN`, `NATURAL_JOIN`, `NATURAL_LEFT_JOIN`, `NATURAL_CROSS_JOIN`, plus `RIGHT_JOIN`,
`FULL_JOIN`, `NATURAL_RIGHT_JOIN`, `NATURAL_FULL_JOIN` (SQLite 3.39: bundled driver or API 34+). `ON (predicate)` or
`USING column` follows the joined source; both are optional.

```kotlin
data class BookLine(val title: String, val author: String, val editor: String?)

val editor = AUTHOR AS "editor"
val lines = SELECT
  .COLUMNS(BOOK.TITLE, AUTHOR.NAME, editor.NAME.nullable())
  .FROM(BOOK)
  .INNER_JOIN(AUTHOR)
  .ON(BOOK.AUTHOR IS AUTHOR.ID)
  .LEFT_JOIN(editor)
  .ON(BOOK.EDITOR IS editor.ID)
  .mapTo(::BookLine)
```

- **Aliases.** `AUTHOR AS "editor"` creates a new occurrence with its own fields (`editor.NAME`). Create it once in a
  `val` and use that value for the source and its fields; a second `AUTHOR AS "editor"` is a different occurrence, and
  mixing them is rejected. Parenthesize an inline alias in infix form: `SELECT FROM (BOOK AS "b")`.
- **Outer joins and NULL.** A field from the NULL-extended side of an outer join (the joined table of a `LEFT_JOIN`)
  that is `NOT NULL` in the schema must be selected lifted, `editor.NAME.nullable()`, which reads `String?`, and
  `editor.all().nullable()` lifts all columns of the table. Without the lift the query is rejected before SQL, naming
  the field. Filters such as `WHERE (BOOK.ID.IS_NULL())` need no lift, and neither does `count()`.
- **Automatic joins.** A field of a table the query does not join (`AUTHOR.NAME` in a query over `BOOK`) joins it
  automatically with a `LEFT JOIN` when exactly one relationship path leads there. With several (here: `author` and
  `editor`), the query is rejected before SQL, naming the paths; join the one you mean explicitly, as above. With no
  path, it is rejected because the field's table is not a source of the query; join it explicitly. Fields reached
  through a nullable relationship need `.nullable()` like any outer-joined field. Prefer an explicit `INNER_JOIN` when
  the related row always exists: it states the intent and lets the field stay non-null.
- **USING and NATURAL.** `SELECT FROM AUTHOR INNER_JOIN peer USING peer.ID` joins on columns of the same name
  (`USING arrayOf(a, b)` or `.USING(a, b)` for several). NATURAL joins take neither.
- Every typed field renders qualified, so selected join keys are unambiguous.

## Full-text search

A table with a full-text index is searched with `MATCH` through its generated index object, which ranks, highlights
and snippets the matches: [full-text-search.md](full-text-search.md#search).

## Terminals

- `execute()` compiles and returns a list. `compile()` returns a reusable `CompiledSelect<T>`.
- `takeFirst()` returns a plan for `T?`. It adds `LIMIT 1` unless a limit exists. For existence, select a non-null
  field so a NULL value cannot look like a missing row. Use `takeFirst().execute() != null` for a one-time
  check or `count().observe().isNotZero()` for a stream.
- `count()` returns a plan for `Long`. It counts final rows after DISTINCT, GROUP BY and LIMIT, skipping joins
  needed only to load entities. Plain unordered entity queries can use a flat `count(*)`. Other shapes use
  `SELECT count(*) FROM (query)`. A successful count does not verify the row reader.
- Run a plan with `execute()` or [observe it](reactive.md). The default connection resolves at execution.
  Use `usingConnection(connection)` to choose another.
- `useRows { rows -> }` holds a connection while you consume a lazy sequence once inside the block. Keep it
  short and avoid other calls on the same transaction. Use `LIMIT` if you need only the first few rows.

## Compiled plans and parameters

A query is compiled (resolved, rendered to SQL, readers bound) by every `execute()`. For a query that runs often, keep
the plan, and make the varying values parameters:

```kotlin
object BookQueries {
  private val authorId = BOOK.AUTHOR.asParameter("authorId")
  private val minPages = BOOK.PAGES.asParameter("minPages")

  private val byAuthorPlan = (
      SELECT
          FROM BOOK
          WHERE ((BOOK.AUTHOR IS authorId) AND (BOOK.PAGES GREATER_OR_EQUAL minPages))
          ORDER_BY BOOK.TITLE.ASC()
      )
    .compile()

  fun byAuthor(id: Long, pages: Int) = byAuthorPlan.bind(
    authorId TO id,
    minPages TO pages
  )
}

val books = BookQueries
  .byAuthor(
    id = 7L,
    pages = 100
  )
  .execute()
```

- `field.asParameter("name")` creates a parameter typed and encoded like the field; use it wherever a value of that
  type goes. The name is for diagnostics; identity decides binding.
- `bind(…)` returns a new bound plan; every parameter must be bound exactly once. A query with parameters cannot be
  `execute()`d unbound.
- Plans are immutable and thread-safe: keep them in properties. `takeFirst()` and `count()` plans bind the same way.
- `observe()` works on bound plans, so a screen can observe `byAuthor(id, pages)`.
- Parameters are not allowed in view definitions; mutations bind on the statement: `statement.bind(…).execute()`.
