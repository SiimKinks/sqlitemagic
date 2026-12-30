package com.siimkinks.sqlitemagic.shared

import com.siimkinks.sqlitemagic.AuthorTable.Companion.AUTHOR
import com.siimkinks.sqlitemagic.BookFtsTable.Companion.BOOK_FTS
import com.siimkinks.sqlitemagic.BookTable.Companion.BOOK
import com.siimkinks.sqlitemagic.DbConnection
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.SqliteMagicDatabase
import com.siimkinks.sqlitemagic.coroutines.await
import com.siimkinks.sqlitemagic.coroutines.withTransaction
import com.siimkinks.sqlitemagic.insert
import com.siimkinks.sqlitemagic.testBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

internal class TestBuilderTest {
  @Test
  fun `each builder has its own database and keeps its rows`() {
    val builders = List(2) { newDatabase() }
    builders
      .first()
      .openNewConnection()
      .use { connection ->
        Author(name = "Ada")
          .insert()
          .usingConnection(connection)
          .execute()
      }

    assertEquals(
      expected = listOf(1L, 0L),
      actual = builders.map { builder ->
        builder
          .openNewConnection()
          .use { connection ->
            (SELECT FROM AUTHOR)
              .usingConnection(connection)
              .count()
              .execute()
          }
      }
    )
  }

  @Test
  fun `databases used at the same time stay separate`() = runBlocking {
    val books = List(64) { database ->
      List(5) {
        Book(
          id = it + 1L,
          title = "Notes $database-$it",
          author = Author(
            id = it + 1L,
            name = "Ada $database-$it"
          )
        )
      }
    }

    assertEquals(
      expected = books.map { listOf(it, it) },
      actual = books
        .map {
          async(Dispatchers.Default) {
            newDatabase()
              .openNewConnection()
              .use { connection -> connection.storeAndRead(it) }
          }
        }
        .awaitAll()
    )
  }

  private suspend fun DbConnection.storeAndRead(books: List<Book>): List<List<Book>> {
    withTransaction {
      books.forEach {
        it
          .insert()
          .usingConnection(this@storeAndRead)
          .await()
      }
    }
    return listOf(ALL, MATCHING).map {
      it
        .usingConnection(this)
        .execute()
    }
  }

  private fun newDatabase() = SqliteMagic
    .testBuilder()
    .database(SqliteMagicDatabase())
    .driver(newDriver())

  private companion object {
    val ALL = SELECT FROM BOOK ORDER_BY BOOK.ID.ASC()
    val MATCHING = (
      SELECT
          FROM BOOK
          WHERE (BOOK_FTS MATCH "notes")
          ORDER_BY BOOK.ID.ASC()
    )
  }
}
