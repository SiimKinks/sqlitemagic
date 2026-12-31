# Queries

SELECT shapes and their result types, clauses, joins, mapping, nesting, CTEs, compounds, terminals and compiled
plans. Expressions used inside queries are in [expressions.md](expressions.md). Examples use the schema in
[SKILL.md](../SKILL.md#example-schema).

## Contents

- [Shapes and results](#shapes-and-results)
- [Writing a query](#writing-a-query)
- [Entity queries](#entity-queries)
- [Columns, rows and mapping](#columns-rows-and-mapping)
- [Filtering, grouping, ordering, pagination](#filtering-grouping-ordering-pagination)
- [Joins and aliases](#joins-and-aliases)
- [Full-text search](#full-text-search)
- [Subqueries and derived sources](#subqueries-and-derived-sources)
- [Lists in rows](#lists-in-rows)
- [Common table expressions](#common-table-expressions)
- [Compound queries](#compound-queries)
- [Terminals](#terminals)
- [Compiled plans and parameters](#compiled-plans-and-parameters)

## Shapes and results

| Query | `execute()` returns |
| --- | --- |
| `SELECT FROM BOOK` | `List<Book>` |
| `SELECT.DISTINCT FROM BOOK` | `List<Book>`, distinct rows |
| `SELECT COLUMN BOOK.TITLE FROM BOOK` | `List<String>` (the field's type; `List<String?>` for a nullable column) |
| `SELECT DISTINCT BOOK.PAGES FROM BOOK` | `List<Int>`, distinct values |
| `SELECT.COLUMNS(BOOK.ID, BOOK.TITLE).FROM(BOOK)` | `List<Row2<Long, String>>`; two to nine values give `Row2`…`Row9` |
| `SELECT.COLUMNS(AUTHOR, COUNT(BOOK.ID)).FROM(AUTHOR)…` | `List<Row2<Author, Long>>`: a table is one value, its entity |
| `SELECT.COLUMNS(AUTHOR, booksOfAuthor).FROM(AUTHOR)…` | `List<Row2<Author, List<Book>>>` with `booksOfAuthor` from [`asList()`](#lists-in-rows) |
| `SELECT.COLUMNS(BOOK.ID, AUTHOR.all()).FROM(BOOK)…` | `List<SelectedRow>`: any `all()` list or more than nine values |
| `….mapTo(::BookRow)` | `List<BookRow>`, constructor arguments checked against the selected types |
| `….mapTo { row -> … }` | your type, from a wide `SelectedRow` row |
| `SELECT.COLUMNS(AUTHOR.ID, AUTHOR.NAME).FROM(AUTHOR).mapTo(AUTHOR)` | `List<Author>`, partial entities: the unselected `nickname` reads `null` |
| `.takeFirst()` | the row type, nullable: `Book?`, `String?` |
| `.count()` | `Long`: the number of rows the query returns |

`Row2`…`Row9` are data classes with `first`…`ninth` and destructuring: `val (id, title) = row`.

## Writing a query

```kotlin
val longBooks = (
    SELECT
        FROM BOOK
        WHERE ((BOOK.PAGES GREATER_THAN 500) AND (BOOK.STATUS IS BookStatus.PUBLISHED))
        ORDER_BY BOOK.TITLE.ASC()
        LIMIT 20
    )
  .execute()

val sameQuery = SELECT
  .FROM(BOOK)
  .WHERE((BOOK.PAGES GREATER_THAN 500) AND (BOOK.STATUS IS BookStatus.PUBLISHED))
  .ORDER_BY(BOOK.TITLE.ASC())
  .LIMIT(20)
```

- Infix form: wrap the statement in parentheses, one clause per line, and call the terminal on the closing
  parenthesis. Dot form: one call per line. Both build the same immutable query.
- Clause arguments in infix form are parenthesized when they are expressions; a single field or value needs none
  (`LIMIT 20`, `ORDER_BY BOOK.TITLE.ASC()`). Several terms in infix form take an array:
  `ORDER_BY arrayOf(BOOK.STATUS.ASC(), BOOK.TITLE.ASC())`, `GROUP_BY arrayOf(…)`; the dot form takes varargs.
- After the last clause come, in any order, the final configuration calls `queryDeep()`, `mapTo(…)` (after `readAs`),
  `readAs(…)` and `usingConnection(…)`; then the terminal. No clause follows them.
- Every call returns a new query. Assign or chain the result; `query.WHERE(p)` alone changes nothing.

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
- `mapTo(BOOK)` builds partial entities from plain selected fields of that table and tables its relationships reach.
  A required property that is not selected is rejected before SQL (`Book.title is required; select "book"."title"`):
  every non-null property, also one with a Kotlin default (generated readers do not use constructor defaults), and a
  required relationship needs its target's fields unless the target builds from its ID alone. Nullable properties not
  selected read `null`. Partial entities are for reading; write them back only with
  `persist().ignoreNullValues()` or prefer a DTO.
- A table object among the selected values (`AUTHOR`, or an alias of it) is one value: its whole entity, read from
  the columns `SELECT FROM AUTHOR` selects. It is one slot of `RowN` and one parameter of `mapTo(::Dto)`, so an entity
  with aggregates needs no hand-built model:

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

  The value selects the columns and relationship joins `SELECT FROM AUTHOR` would: a related object its ID cannot
  build is joined and read in full, and `.queryDeep()` after the last clause reads every recursively handled one in
  full, for every entity value of the query. A relationship joins through an occurrence the query already has when
  its `ON` is exactly `fk IS id`, or through an earlier one, the `FROM` table included, that the parent's own `ON`
  matches that way, so two values share their joins; each value still selects its own columns. A table the query
  does not name joins automatically when one relationship path leads there, as its fields do. Select an occurrence
  that an outer join can NULL-extend with `.nullable()`; it reads `null` when every column of that table's row is
  NULL, and without it the query is rejected before SQL:

  ```kotlin
  val editor = AUTHOR AS "editor"
  val withEditors: List<Row2<Book, Author?>> = (
      SELECT.COLUMNS(BOOK, editor.nullable())
          FROM BOOK
          LEFT_JOIN editor ON (BOOK.EDITOR IS editor.ID)
      )
    .execute()
  ```

  Here `BOOK` reads its `editor` from the `editor` join and joins `author` automatically, both in full since `Author`
  has a required `name`; `queryDeep()` matters only for related objects that can be built from their IDs. Entity
  values work in `DISTINCT`, `count()`, `EXISTS`, [derived sources and CTEs](#subqueries-and-derived-sources) and
  [compounds](#compound-queries); `mapTo(BOOK)` and `INSERT … SELECT` take plain values only, and a wide selection
  whose only value is an entity is rejected: `SELECT FROM AUTHOR` reads one entity, and `SELECT COLUMN source[AUTHOR]`
  the entity of a [derived source or CTE](#subqueries-and-derived-sources).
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
- `LIMIT n`, then `OFFSET m` (`Int` or `Long`). OFFSET reads and discards the skipped rows; for deep pages, keyset
  pagination is faster:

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

## Subqueries and derived sources

```kotlin
val prolificIds = SELECT
  .COLUMN(BOOK.AUTHOR)
  .FROM(BOOK)
  .GROUP_BY(BOOK.AUTHOR)
  .HAVING(COUNT() GREATER_THAN 10L)

val prolific = SELECT FROM AUTHOR WHERE (AUTHOR.ID IN prolificIds)

val withBooks = SELECT FROM AUTHOR WHERE EXISTS(SELECT COLUMN BOOK.ID FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID))

val latestTitle = (SELECT COLUMN BOOK.TITLE FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID) ORDER_BY BOOK.ID.DESC())
  .asScalar() AS "latest_title"
val authorsWithLatest = SELECT.COLUMNS(AUTHOR.NAME, latestTitle).FROM(AUTHOR)
```

- `x IN query` / `NOT_IN` take a one-column query whose type matches `x`.
- `EXISTS(query)`/`NOT_EXISTS(query)` are prefix calls returning a non-null predicate; the selection does not matter.
- `query.asScalar()` turns a one-column query into a value for projections, comparisons, `SET` values and function
  arguments. It is nullable (no rows give NULL; several rows take the first): give it a fallback with `IFNULL` where a
  non-null value is needed.
- Correlation follows SQL: a field of a table that the nested query does not use itself refers to the enclosing
  query's row (`AUTHOR.ID` above). To read another row of a table the outer query also uses, alias the inner one.
- A query used as a source is a derived table: `val totals = query AS "totals"` (the alias is optional for one use).
  Read its outputs with `totals[selectedExpression]`, passing the instance the inner query selected (a not nullable
  column of `table.all().nullable()` is passed with its `.nullable()`, as in `totals[BOOK.TITLE.nullable()]`):

  ```kotlin
  val pageTotal = TOTAL(BOOK.PAGES) AS "page_total"
  val totals = SELECT
    .COLUMNS(BOOK.AUTHOR, pageTotal)
    .FROM(BOOK)
    .GROUP_BY(BOOK.AUTHOR) AS "totals"
  val byPages = SELECT
    .COLUMNS(AUTHOR.NAME, totals[pageTotal])
    .FROM(AUTHOR)
    .INNER_JOIN(totals)
    .ON(AUTHOR.ID IS totals[BOOK.AUTHOR])
    .ORDER_BY(totals[pageTotal].DESC())
  ```

- A derived source or CTE exports an entity value's columns as `occurrence.column` (`author.id`) and the columns of
  its joined relationships by their path (`book.author.id`). Exports that repeat a name are rejected when the query
  becomes a source, as `SELECT.COLUMNS(BOOK, BOOK.TITLE)` repeats `book.title`: alias the field
  (`BOOK.TITLE AS "title"`). Read the entity with `source[AUTHOR]` and its own fields with `source[AUTHOR.NAME]`:

  ```kotlin
  val bookCount = COUNT(BOOK.ID) AS "book_count"
  val authorTotals = (
      SELECT.COLUMNS(AUTHOR, bookCount)
          FROM AUTHOR
          LEFT_JOIN BOOK ON (BOOK.AUTHOR IS AUTHOR.ID)
          GROUP_BY AUTHOR.ID
      ) AS "author_totals"
  val prolific: List<Row2<Author, Long>> = (
      SELECT.COLUMNS(authorTotals[AUTHOR], authorTotals[bookCount])
          FROM authorTotals
          WHERE (authorTotals[bookCount] GREATER_THAN 10L)
      )
    .execute()
  ```

  `source[AUTHOR]` reads the related objects the inner query reads; `queryDeep()` of the outer query does not change
  it. `queryDeep()` on a column selection throws `IllegalArgumentException` when no table is among its values, as
  in scalar rows, `all()` lists or entity values that come only from sources. Select it with
  `source[AUTHOR].nullable()` where an outer join can leave the source NULL, and read an entity that the inner query
  selects with `.nullable()` as `source[BOOK.nullable()]`. Keep the instance to read it from a `SelectedRow`, as for
  `source[expression]`. `SELECT FROM authorTotals` keeps the inner row type (`Row2<Author, Long>`); select only the
  entity with `SELECT COLUMN authorTotals[AUTHOR] FROM authorTotals` (`List<Author>`), or `SELECT DISTINCT`.
- A nested query never chooses a connection; call `usingConnection` on the outermost query only. Mapping of a nested
  query (`mapTo`) is ignored where SQL consumes it.

## Lists in rows

`query.asList()` reads all rows that a query returns for each row of the enclosing query: an author with their books, an
order with its lines. Use it instead of a query per row, or a join whose rows are grouped in Kotlin.

```kotlin
data class AuthorWithBooks(val author: Author, val books: List<Book>)

val books = (
    SELECT FROM BOOK
        WHERE (BOOK.AUTHOR IS AUTHOR.ID)
        ORDER_BY BOOK.TITLE.ASC()
    )
  .asList()
val authorsWithBooks: List<AuthorWithBooks> = (
    SELECT.COLUMNS(AUTHOR, books)
        FROM AUTHOR
        ORDER_BY AUTHOR.NAME.ASC()
        LIMIT 20
    )
  .mapTo(::AuthorWithBooks)
  .execute()
```

- Correlation is that of [subqueries](#subqueries-and-derived-sources): `AUTHOR.ID` is the enclosing query's row. Alias
  the inner table to list rows of the same table (`val child = CATEGORY AS "child"`).
- The list's query is a normal query. `ORDER_BY` orders the list and `LIMIT 3` takes three rows per author, while
  `LIMIT` of the enclosing query counts authors. Unlike `asScalar()`, it keeps `mapTo` and `queryDeep()`. For a
  many-to-many relationship, join the link table inside it.
- No matching rows read as an empty list, never `null`. For at most one row use `LIMIT 1` and `books.firstOrNull()`.
- Several lists in one selection do not multiply each other. The query of a list can select lists itself, and those can
  use the columns of every enclosing query.
- Read a list from a wide row with `row[books]`, using the instance that is selected.
- Select lists in the outermost query or in the query of another list. A query with a list is rejected as a derived
  source, CTE, compound arm, view, `mapTo(TABLE)` or `INSERT … SELECT`. The other way round works: the list's query can
  use all of them.
- A list is a value of the row only: `WHERE` and `ORDER_BY` do not take it. Filter by it with `EXISTS(query)`, sort by
  its size with a `COUNT()` subquery and `asScalar()`.
- `SELECT.DISTINCT` must also select the enclosing columns that its lists use, directly or in a selected entity.
- Inside a list, the columns of the enclosing row are bound values. Raw SQL there cannot name them, and `RANK`, `BM25`,
  `HIGHLIGHT` or `SNIPPET` of the enclosing query's search must be selected in the enclosing query.
- `observe()` also emits when a table of a list changes. `takeFirst()` loads the lists of one row, `count()` none, and
  `useRows` loads them as it reads: row by row on the bundled driver and for 16 rows at a time on the others.
- Lists and rows come from the same state of the database, unless the query reads on the write connection: in a
  transaction, in an in-memory database, with `readerConnections(0)` or `AndroidSQLiteDriver`, or when it reads
  temporary tables or undeclared raw SQL. There, rows and lists that `useRows` reads later include what its block
  writes, and outside a transaction another process or another `DbConnection` open on the same file can write in
  between.

### Several results in one query

A selection without a `FROM` returns one row, and its lists and scalar subqueries can be unrelated. It reads
everything a screen shows from the same state of the database, and observes it as one value:

```kotlin
data class AuthorScreen(val author: Author?, val latest: List<Book>, val bookCount: Long)

fun authorScreen(authorId: Long): Flow<AuthorScreen> {
  val author = (SELECT FROM AUTHOR WHERE (AUTHOR.ID IS authorId)).asList()
  val latest = (
      SELECT FROM BOOK
          WHERE (BOOK.AUTHOR IS authorId)
          ORDER_BY BOOK.ID.DESC()
          LIMIT 5
      )
    .asList()
  val bookCount = (SELECT COLUMN COUNT() FROM BOOK WHERE (BOOK.AUTHOR IS authorId)).asScalar()
  return SELECT
    .COLUMNS(author, latest, bookCount)
    .mapTo { authors, books, count ->
      AuthorScreen(
        author = authors.firstOrNull(),
        latest = books,
        bookCount = count ?: 0
      )
    }
    .takeFirst()
    .observe()
    .runQuery()
}
```

- Use `asList()` for rows and entities, also for a single one, and `asScalar()` for a count or another single value.
- `takeFirst()` returns the one row, which always exists: with no matching data its lists are empty and its counts `0`.
- More than nine values are read from a `SelectedRow`, as in any selection.
- A change to any of the tables runs all of it again. Observe unrelated parts of a screen separately.

When Kotlin decides between the queries, or to combine compiled and raw queries, use `query { }`. All queries
in its block read the same state of the database:

```kotlin
import com.siimkinks.sqlitemagic.query

sealed interface Search {
  data class Books(val books: List<Book>) : Search
  data class Suggestions(val authors: List<Author>) : Search
}

fun search(title: String) = query {
  val books = (SELECT FROM BOOK WHERE (BOOK.TITLE LIKE "$title%")).execute()
  when {
    books.isEmpty() -> Search.Suggestions((SELECT FROM AUTHOR ORDER_BY AUTHOR.NAME.ASC() LIMIT 5).execute())
    else -> Search.Books(books)
  }
}
```

- It returns a `SnapshotQuery<T>`, a reusable value like any query: `execute()` runs it, `usingConnection(…)` picks
  its connection, and the adapters add `await()` and `observe()` ([reactive.md](reactive.md)).
- `observe()` emits the results directly, without `runQuery()`, and follows the tables that the last run read.
- The block only reads and builds the result. It runs again after every change, and holds a connection until it
  returns. Writes in it throw `IllegalStateException`; to read and then write, use a transaction.
- Run the queries with `execute()` or `useRows` on the block's own thread. Other threads and `runBlocking` read their
  own state. Do not wait for them in the block: without readers (in-memory database, `readerConnections(0)`,
  `AndroidSQLiteDriver`) they cannot run until it returns, and time out.
- In an observed one, a raw SELECT defines its tables with `observes(…)`. Temporary tables are read only when it runs
  in a transaction or the connection has no readers.

## Common table expressions

`WITH` declares up to three CTEs inline with typed handles; more go through `asCte()` handles and a no-argument
lambda. With `prolificIds` from [the subquery section](#subqueries-and-derived-sources):

```kotlin
val prolificCte = (prolificIds AS "prolific_ids").asCte()

val prolificAuthors = WITH(prolificCte) { ids ->
  SELECT
    .FROM(AUTHOR)
    .INNER_JOIN(ids)
    .ON(AUTHOR.ID IS ids[BOOK.AUTHOR])
}
```

- Name a CTE with `(query AS "name").asCte()`; unnamed ones get generated names. Read its outputs with
  `cte[selectedExpression]`, as with derived sources.
- `WITH` returns the finished main query: final configuration, nesting and terminals follow, clauses do not.
- Recursive CTEs are not supported; use raw SQL for them.
- Prefer a CTE when the same subquery is used more than once or a query reads better in steps; otherwise a subquery
  or join is equivalent.

## Compound queries

```kotlin
val names = ((SELECT COLUMN AUTHOR.NAME FROM AUTHOR) UNION (SELECT COLUMN AUTHOR.NICKNAME FROM AUTHOR))
  .ORDER_BY(AUTHOR.NAME.ASC())
```

- `UNION`, `UNION_ALL`, `INTERSECT`, `EXCEPT`, infix or with a dot. The left arm decides the result type and readers;
  the right arm must have the same type or a subtype. A one-column `UNION`/`UNION_ALL` with a nullable right arm reads
  nullable (`String?` here); with several columns, select the value `.nullable()` in the left arm.
- `ORDER_BY`, `LIMIT` and `OFFSET` after the last arm apply to the whole compound; its `ORDER_BY` terms name the first
  arm's fields.
- Map after compounding, `(a UNION b).mapTo(::Dto)`: an arm mapped with a function is rejected.
- Arms with entity values select an entity of the same table in the same place (an aliased occurrence counts), or the
  compound is rejected; with `UNION`/`UNION_ALL`, select it `.nullable()` in the left arm when the right arm's is.
  `queryDeep()` of the compound deepens every arm; an entity of a derived source keeps its source's depth, so arms of
  different depths fail with SQLite's column-count error, or, when their column counts happen to match, are
  rejected when the compound is compiled.
- Prefer `UNION_ALL` when duplicates are impossible or wanted; `UNION` sorts to remove them.

## Terminals

| Terminal | Does | Notes |
| --- | --- | --- |
| `execute()` | runs and reads every row into a `List` | blocking; compiles the query on every call |
| `takeFirst()` | a plan for the first row; `.execute()` returns `T?` | adds `LIMIT 1` unless the query has a LIMIT |
| `count()` | a plan for `SELECT count(*) FROM (query)` (flat `SELECT count(*) FROM … WHERE …` for a plain, unordered entity query); `.execute()` returns `Long` | counts the final rows, DISTINCT, GROUP BY and LIMIT included; skips joins only entity reads need |
| `useRows { rows -> }` | runs and hands a lazy `Sequence` to the block | rows valid only inside the block, iterable once, connection held until it returns |
| `compile()` | a reusable plan, `CompiledSelect<T>` | thread-safe; `execute()`, `useRows`, `bind`, `observe()` |
| adapter `observe()` | a stream re-run when read tables change | [reactive.md](reactive.md) |

- `takeFirst()` and `count()` return plans: call `.execute()` (or `observe()`) on them.
- Test existence with `takeFirst().execute() != null` on the ID or another NOT NULL column (a NULL value also reads
  as `null`), with `EXISTS`, or with `count().observe().isNotZero()` in a stream.
- Use `useRows` to stream large results without building a list; keep the block short and free of other database calls
  on the same thread's transaction. To read only the first rows, add `LIMIT` instead of stopping early in the block.
- `usingConnection(connection)` picks another `DbConnection` for the query; the default connection is resolved when
  the terminal runs.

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

val books = BookQueries.byAuthor(id = 7L, pages = 100).execute()
```

- `field.asParameter("name")` creates a parameter typed and encoded like the field; use it wherever a value of that
  type goes. The name is for diagnostics; identity decides binding.
- `bind(…)` returns a new bound plan; every parameter must be bound exactly once. A query with parameters cannot be
  `execute()`d unbound.
- Plans are immutable and thread-safe: keep them in properties. `takeFirst()` and `count()` plans bind the same way.
- `observe()` works on bound plans, so a screen can observe `byAuthor(id, pages)`.
- Parameters are not allowed in view definitions; mutations bind on the statement: `statement.bind(…).execute()`.
