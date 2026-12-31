# Nested queries and compounds

Examples use the [example schema](../SKILL.md#example-schema). See [queries](queries.md) for result types and joins.

## Contents

- [Subqueries and derived sources](#subqueries-and-derived-sources)
- [Lists in rows](#lists-in-rows)
- [Several results in one query](#several-results-in-one-query)
- [Common table expressions](#common-table-expressions)
- [Compound queries](#compound-queries)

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
  source, CTE, compound arm, view, `mapTo(TABLE)` or `INSERT … SELECT`. The list's own query can use all of them.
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
