package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.internal.sql.SelectNode

/**
 * List of the rows that a query returns for each row of the enclosing query.
 *
 * Create one with [asList] and select it among other values. A selected row reads it with the same instance, as in
 * `row[books]`, so keep the instance that is selected.
 *
 * @param T Row type of the query
 */
class ListValue<out T> internal constructor(internal val node: SelectNode<T, *>) : SelectValue<ListRows, List<T>> {
  override fun toString() = "list"
}

/**
 * Stored type of a selected list. No column has this type, so the typed `INSERT … SELECT` stages do not accept a
 * selection with a list.
 */
class ListRows private constructor()

/**
 * Convert this query into a list value, which reads all rows that the query returns for a row of the enclosing query.
 *
 * Select it with `SELECT.COLUMNS` or `SELECT.DISTINCT`. Columns of tables that this query does not select from refer to
 * the enclosing query, as in [asScalar], and are bound as values of its row. A row without matches has an empty list.
 * The rows are read as this query reads them, including its `mapTo` and `queryDeep()`, in the order of its `ORDER_BY`.
 * Its `LIMIT` applies to each list.
 *
 * The lists are loaded with separate SQL statements while the rows of the enclosing query are read, from the same state
 * of the database. When the query reads on the write connection, as in a transaction, lists loaded after a write in the
 * block of `useRows` include that write. Observing the enclosing query also observes the tables of the lists.
 *
 * A list can be selected by the outermost query or by the query of another list. A query that selects a list cannot be
 * a subquery source, a common table expression, a part of a compound SELECT, a view or the source of an INSERT.
 *
 * Example:
 * ```
 * data class AuthorWithBooks(val author: Author, val books: List<Book>)
 *
 * val books = (SELECT FROM BOOK WHERE (BOOK.AUTHOR IS AUTHOR.ID) ORDER_BY BOOK.TITLE.ASC()).asList()
 * (SELECT.COLUMNS(AUTHOR, books) FROM AUTHOR)
 *     .mapTo(::AuthorWithBooks)
 * ```
 *
 * @return List of the rows of this query
 * @throws IllegalArgumentException if this query uses a connection; choose it on the outermost query
 */
fun <T> SelectQuery<T, *>.asList() = ListValue(nestedNode())
