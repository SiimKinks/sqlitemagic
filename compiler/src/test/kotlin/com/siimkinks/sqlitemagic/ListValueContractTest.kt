package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.utils.PlainKotlinCompilation
import com.siimkinks.sqlitemagic.utils.assertCompilationError
import com.siimkinks.sqlitemagic.utils.isOk
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

internal class ListValueContractTest {
  @Test
  fun `lists keep the row types of their queries`() {
    PlainKotlinCompilation
      .compile(
        fileName = "ListValueConsumer.kt",
        contents = """
          package downstream.listvalue

          import com.siimkinks.sqlitemagic.CompiledFirst
          import com.siimkinks.sqlitemagic.IS
          import com.siimkinks.sqlitemagic.ListValue
          import com.siimkinks.sqlitemagic.Required
          import com.siimkinks.sqlitemagic.Row2
          import com.siimkinks.sqlitemagic.Row3
          import com.siimkinks.sqlitemagic.SELECT
          import com.siimkinks.sqlitemagic.SqlExpression
          import com.siimkinks.sqlitemagic.SqlNullable
          import com.siimkinks.sqlitemagic.Table
          import com.siimkinks.sqlitemagic.asList
          import com.siimkinks.sqlitemagic.mapTo
          import typewitness.Exact
          import typewitness.exactType

          class Author
          class Book
          data class AuthorWithBooks(val author: Author, val books: List<Book>)

          fun verify(
            author: Table<Author>,
            book: Table<Book>,
            id: SqlExpression<Long, Required, Long>,
            name: SqlExpression<String, SqlNullable, String?>
          ) {
            val books = (SELECT FROM book WHERE (id IS id)).asList()
            val names = (SELECT COLUMN name FROM book).asList()
            val nested = (SELECT.COLUMNS(id, books) FROM author).asList()
            val row = SELECT.COLUMNS(author, books, names)
                .FROM(author)
                .takeFirst()
            val mapped = (SELECT.COLUMNS(author, books) FROM author)
                .mapTo(::AuthorWithBooks)
                .takeFirst()
            val wide = SELECT.COLUMNS(outputs = arrayOf(id, books, names))
                .FROM(author)
                .mapTo { it[books] to it[names] }
                .takeFirst()

            val booksType = books.exactType()
            val exactBooks: Exact<ListValue<Book>> = booksType
            val namesType = names.exactType()
            val exactNames: Exact<ListValue<String?>> = namesType
            val nestedType = nested.exactType()
            val exactNested: Exact<ListValue<Row2<Long, List<Book>>>> = nestedType
            val rowType = row.exactType()
            val exactRow: Exact<CompiledFirst<Row3<Author, List<Book>, List<String?>>>> = rowType
            val mappedType = mapped.exactType()
            val exactMapped: Exact<CompiledFirst<AuthorWithBooks>> = mappedType
            val wideType = wide.exactType()
            val exactWide: Exact<CompiledFirst<Pair<List<Book>, List<String?>>>> = wideType
          }
        """
      )
      .isOk()
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
    delimiter = '|',
    value = [
      "list as one column | val invalid = SELECT.COLUMN(books) | Argument type mismatch",
      "list in a predicate | val invalid = id IS books | Argument type mismatch",
      "list of a raw query | val invalid = SELECT.RAW(sql).asList() | receiver type mismatch"
    ]
  )
  fun `lists outside a selection do not compile`(
    label: String,
    program: String,
    diagnostic: String
  ) {
    PlainKotlinCompilation
      .compile(
        fileName = "RejectedListValue.kt",
        contents = """
          package downstream.listvalue

          import com.siimkinks.sqlitemagic.IS
          import com.siimkinks.sqlitemagic.ListValue
          import com.siimkinks.sqlitemagic.Required
          import com.siimkinks.sqlitemagic.SELECT
          import com.siimkinks.sqlitemagic.SqlExpression
          import com.siimkinks.sqlitemagic.asList

          fun verify(
            books: ListValue<String>,
            id: SqlExpression<Long, Required, Long>,
            sql: String
          ) {
            $program
          }
        """
      )
      .assertCompilationError(diagnostic)
  }
}
