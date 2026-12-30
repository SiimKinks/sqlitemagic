package com.siimkinks.sqlitemagic.shared

import com.siimkinks.sqlitemagic.AuthorTable.Companion.AUTHOR
import com.siimkinks.sqlitemagic.CONCAT
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.UPDATE
import com.siimkinks.sqlitemagic.coroutines.await
import com.siimkinks.sqlitemagic.coroutines.observe
import com.siimkinks.sqlitemagic.coroutines.runQueryOnce
import com.siimkinks.sqlitemagic.coroutines.withTransaction
import com.siimkinks.sqlitemagic.inTransaction
import com.siimkinks.sqlitemagic.insert
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

internal class TransactionsTest : DatabaseTest() {
  @Test
  fun `a transaction stores all of its writes or none`() {
    inTransaction {
      insert("Ada")
      inTransaction {
        insert("Alan")
      }
    }
    assertFailsWith<IllegalStateException> {
      inTransaction {
        insert("Åsa")
        error("roll back")
      }
    }

    assertEquals(
      expected = listOf("Ada", "Alan"),
      actual = names()
    )
  }

  @Test
  fun `a suspending transaction keeps its writes together on every dispatcher`() = runBlocking {
    val inserted = CompletableDeferred<Unit>()
    val read = CompletableDeferred<Unit>()
    val transaction = launch {
      withTransaction {
        Author(name = "Ada")
          .insert()
          .await()
        withContext(Dispatchers.Default) {
          Author(name = "Alan")
            .insert()
            .await()
        }
        inserted.complete(Unit)
        read.await()
      }
    }

    inserted.await()
    val during = withContext(Dispatchers.Default) {
      names()
    }
    read.complete(Unit)
    transaction.join()

    assertEquals(
      expected = listOf(emptyList(), listOf("Ada", "Alan")),
      actual = listOf(during, names())
    )
  }

  @Test
  fun `writers on many threads take turns`() = runBlocking {
    List(8) { writer ->
      async(Dispatchers.Default) {
        repeat(25) {
          insert("$writer-$it")
        }
        (SELECT FROM AUTHOR)
          .count()
          .observe()
          .runQueryOnce()
      }
    }
    .awaitAll()
    List(8) {
      async(Dispatchers.Default) {
        withTransaction {
          (
            UPDATE
                TABLE AUTHOR
                SET (AUTHOR.NAME to (AUTHOR.NAME CONCAT "+"))
          )
          .await()
        }
      }
    }
    .awaitAll()

    assertEquals(
      expected = List(200) { "${it / 25}-${it % 25}++++++++" }
        .sorted(),
      actual = names()
    )
  }

  private fun insert(name: String) = Author(name = name)
    .insert()
    .execute()

  private fun names() = (
    SELECT
        COLUMN AUTHOR.NAME
        FROM AUTHOR
        ORDER_BY AUTHOR.NAME.ASC()
  )
  .execute()
}
